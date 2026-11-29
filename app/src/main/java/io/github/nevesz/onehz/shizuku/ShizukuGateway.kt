package io.github.nevesz.onehz.shizuku

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import io.github.nevesz.onehz.access.ForegroundTracker
import io.github.nevesz.onehz.access.LocalSettings
import io.github.nevesz.onehz.access.LocalVideo
import io.github.nevesz.onehz.access.OneHzAccessibilityService
import io.github.nevesz.onehz.access.TouchTracker
import io.github.nevesz.onehz.core.VideoConfig
import io.github.nevesz.onehz.core.VideoSignals
import io.github.nevesz.onehz.diagnostic.Diagnostics
import io.github.nevesz.onehz.diagnostic.InputMonitorState
import io.github.nevesz.onehz.engine.OneHzEngine
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * What the engine needs to control the display.
 *
 * - PERMISSION_REQUIRED: WRITE_SECURE_SETTINGS has not been granted over ADB yet.
 * - SERVICE_UNAVAILABLE: the permission is there, but the accessibility service is off.
 * - READY: both are in place. Nothing else is needed, ever: no Shizuku, no ADB session and
 *   no Developer options.
 * - NOT_RUNNING: unused; kept so existing `when` branches stay exhaustive.
 */
enum class ShizukuState { NOT_RUNNING, PERMISSION_REQUIRED, READY, SERVICE_UNAVAILABLE }

/**
 * Single entry point for privileged operations, now fully in-process.
 *
 * The name and public API are kept from the Shizuku version so the engine, the arbiter and
 * the UI did not have to change. Everything is backed by [LocalSettings] (one-time
 * WRITE_SECURE_SETTINGS grant) and [OneHzAccessibilityService] (touch + foreground).
 * Operations that need shell access (forced Doze, the Samsung System keys) fail closed.
 */
object ShizukuGateway {

    private const val TAG = "Access"

    val state = MutableStateFlow(ShizukuState.PERMISSION_REQUIRED)

    /** Non-null while READY. Callers only check it against null. */
    @Volatile
    var service: Any? = null
        private set

    /** True while foreground changes are pushed from the accessibility service. */
    @Volatile
    var foregroundMonitorActive = false
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor =
        Executors.newSingleThreadExecutor { r -> Thread(r, "OneHzAccess").apply { isDaemon = true } }

    @Volatile
    private var appContext: Context? = null
    private var initialized = false
    private var destroyed = false

    @Volatile
    private var monitoringRequested = false

    private var initializedOnce = false

    private var onReady: (() -> Unit)? = null
    private var onUnavailable: (() -> Unit)? = null

    private val ready = Any()

    fun init(
        context: Context,
        onReady: () -> Unit,
        onUnavailable: () -> Unit
    ) {
        if (initialized) return
        initialized = true
        appContext = context.applicationContext
        LocalSettings.init(context)
        this.onReady = onReady
        this.onUnavailable = onUnavailable
        refresh()
    }

    /** Re-evaluates the permission and the accessibility service. Cheap; no IPC besides PM. */
    fun refresh() {
        executor.execute { evaluate() }
    }

    /** Called by [OneHzAccessibilityService] when it connects or goes away. */
    fun onAccessChanged() {
        refresh()
    }

    /**
     * The UI's "fix it" button. The ADB grant cannot be requested from the phone, so this
     * opens the accessibility page once the permission is in place.
     */
    fun requestPermission() {
        val ctx = appContext ?: return
        OneHzAccessibilityService.openSettings(ctx)
    }

    private fun evaluate() {
        val ctx = appContext ?: return
        if (destroyed) return
        val granted = LocalSettings.hasPermission(ctx)
        val accessOn = OneHzAccessibilityService.connected
        val next = when {
            !granted -> ShizukuState.PERMISSION_REQUIRED
            !accessOn -> ShizukuState.SERVICE_UNAVAILABLE
            else -> ShizukuState.READY
        }
        val wasReady = service != null
        if (next == ShizukuState.READY) {
            service = ready
            publishState(next)
            if (!wasReady) {
                Diagnostics.log(TAG, "ready (secure settings + accessibility)")
                if (monitoringRequested) startTouch()
                onReady?.invoke()
                OneHzEngine.onServiceAvailable()
            }
        } else {
            if (wasReady) {
                TouchTracker.disable()
                ForegroundTracker.setListener(null)
                // Still "ready" for writes here: the engine's stop path restores the user's own
                // refresh-rate cap. Only the accessibility service went away; the secure
                // settings permission is still there, so leaving a low cap behind would strand
                // the display at that rate.
                onUnavailable?.invoke()
            }
            service = null
            foregroundMonitorActive = false
            publishState(next)
            if (wasReady) {
                Diagnostics.inputState.value = InputMonitorState.NO_SERVICE
            } else if (!initializedOnce) {
                onUnavailable?.invoke()
            }
        }
        initializedOnce = true
    }

    // ------------------------------------------------------------------ foreground

    fun foregroundPackage(): String? = ForegroundTracker.current

    fun foregroundPackageFresh(): String? = ForegroundTracker.current

    fun startForegroundMonitoring(): Boolean {
        if (service == null) return false
        ForegroundTracker.setListener { pkg -> OneHzEngine.setForegroundPackage(pkg) }
        foregroundMonitorActive = true
        Diagnostics.foregroundSource.value = "accessibility"
        Diagnostics.log(TAG, "foreground listener active")
        ForegroundTracker.current?.let { OneHzEngine.setForegroundPackage(it) }
        return true
    }

    fun stopForegroundMonitoring() {
        if (!foregroundMonitorActive) return
        foregroundMonitorActive = false
        ForegroundTracker.setListener(null)
        Diagnostics.foregroundSource.value = "off"
    }

    // ------------------------------------------------------------------ Doze (shell-only)

    fun setDozeWhitelisted(packageName: String, enabled: Boolean): Boolean = false

    /** The public battery-optimization exemption is the closest equivalent a normal app can read. */
    fun isDozeWhitelisted(packageName: String): Boolean {
        val ctx = appContext ?: return false
        val power = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return runCatching { power.isIgnoringBatteryOptimizations(packageName) }.getOrDefault(false)
    }

    fun dozeWhitelist(): String = ""

    fun forceIdle(deep: Boolean): Boolean = false

    /** Nothing can be forced without shell access, so there is never anything to undo. */
    fun unforceIdle(): Boolean = true

    fun idleState(): String = ""

    /** PiP windows are not visible without window-content access. */
    fun pipPackage(): String? = null

    // ------------------------------------------------------------------ settings

    fun readSystemRate(key: String): String? =
        LocalSettings.readSystemRate(key).takeIf { it.isNotBlank() }

    fun writeSystemRate(key: String, value: Float): Boolean =
        service != null && LocalSettings.writeSystemRate(key, value.toString())

    fun deleteSystemRate(key: String): Boolean =
        service != null && LocalSettings.deleteSystemRate(key)

    fun readSecureSetting(key: String): String? =
        LocalSettings.readSecureSetting(key).takeIf { it.isNotBlank() }

    fun writeSecureSetting(key: String, value: String): Boolean =
        service != null && LocalSettings.writeSecureSetting(key, value)

    fun deleteSecureSetting(key: String): Boolean =
        service != null && LocalSettings.deleteSecureSetting(key)

    fun writeMode(key: String, mode: Int): Boolean =
        service != null && LocalSettings.writeSecureMode(key, mode)

    fun readGlobalString(key: String): String = LocalSettings.readGlobalString(key)

    fun writeGlobalString(key: String, value: String): Boolean =
        service != null && LocalSettings.writeGlobalString(key, value)

    fun readMode(key: String): Int = LocalSettings.readSecureMode(key)

    fun verifySettings(): String =
        if (appContext == null) "service unavailable" else LocalSettings.describe()

    fun serviceStats(): String {
        val ctx = appContext
        val media = if (ctx != null && LocalVideo.hasSessionAccess(ctx)) "on" else "off"
        return "writes=${LocalSettings.writeCount()} · " +
            "accessibility=${if (OneHzAccessibilityService.connected) "on" else "off"} · " +
            "touch=${if (TouchTracker.enabled) "on" else "off"} · " +
            "foreground=${if (foregroundMonitorActive) "listener" else "off"} · media=$media"
    }

    fun videoPlayback(config: VideoConfig = VideoConfig.DEFAULT): VideoSignals.Verdict {
        val ctx = appContext ?: return VideoSignals.Verdict(VideoSignals.Source.UNKNOWN, null, null)
        if (service == null) return VideoSignals.Verdict(VideoSignals.Source.UNKNOWN, null, null)
        return runCatching { LocalVideo.verdict(ctx, config, ForegroundTracker.current) }
            .getOrElse { VideoSignals.Verdict(VideoSignals.Source.UNKNOWN, null, it.message) }
    }

    fun writeAodBrightness(value: Int): Boolean =
        service != null && LocalSettings.writeAodBrightness(value)

    fun clearAodBrightness(): Boolean = service != null && LocalSettings.clearAodBrightness()

    fun readAodBrightness(): Int = LocalSettings.readAodBrightness()

    // ------------------------------------------------------------------ touch

    fun stopTouchMonitoring() {
        monitoringRequested = false
        TouchTracker.disable()
        Diagnostics.inputState.value = InputMonitorState.STOPPED
        Diagnostics.log(TAG, "touch monitor stopped")
    }

    fun restartInputMonitoring() {
        monitoringRequested = true
        TouchTracker.disable()
        mainHandler.post { startTouch() }
    }

    fun ensureInputMonitoring() {
        monitoringRequested = true
        mainHandler.post { startTouch() }
    }

    private fun startTouch() {
        if (!monitoringRequested) return
        if (service == null || !OneHzAccessibilityService.connected) {
            Diagnostics.inputState.value = InputMonitorState.NO_SERVICE
            return
        }
        if (TouchTracker.enabled) return
        TouchTracker.enable { touching -> OneHzEngine.onTouchState(touching) }
        Diagnostics.inputState.value = InputMonitorState.ACTIVE
        Diagnostics.log(TAG, "touch monitor active (accessibility overlay)")
    }

    private fun publishState(newState: ShizukuState) {
        if (state.value != newState) {
            state.value = newState
            Diagnostics.shizukuState.value = when (newState) {
                ShizukuState.NOT_RUNNING -> "Not running"
                ShizukuState.PERMISSION_REQUIRED -> "WRITE_SECURE_SETTINGS not granted"
                ShizukuState.READY -> "Ready"
                ShizukuState.SERVICE_UNAVAILABLE -> "Accessibility service off"
            }
            Diagnostics.log(TAG, "state=${newState.name}")
        }
    }

    fun destroy() {
        destroyed = true
        monitoringRequested = false
        stopForegroundMonitoring()
        TouchTracker.disable()
        service = null
    }

    /** Copies the one-time ADB grant command; the UI shows it next to the permission row. */
    fun grantCommand(): String = LocalSettings.GRANT_COMMAND
}
