package io.github.nevesz.onehz.access

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import io.github.nevesz.onehz.diagnostic.Diagnostics
import io.github.nevesz.onehz.shizuku.ShizukuGateway

/**
 * Replaces the Shizuku UserService's `getevent` monitor and task-stack listener.
 *
 * - Touch: a 1x1 invisible accessibility overlay with FLAG_WATCH_OUTSIDE_TOUCH. The input
 *   dispatcher sends it one ACTION_OUTSIDE for every new gesture anywhere on screen, without
 *   coordinates (other apps' windows) and without consuming the touch.
 * - Foreground: TYPE_WINDOW_STATE_CHANGED, filtered to real Activities.
 * - Scroll: TYPE_VIEW_SCROLLED keeps a gesture open while content moves.
 *
 * The service never reads window content (canRetrieveWindowContent=false) and never performs
 * actions or gestures.
 */
class OneHzAccessibilityService : AccessibilityService() {

    private var overlay: View? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        addOverlay()
        connected = true
        Diagnostics.log("access", "accessibility service connected")
        ShizukuGateway.onAccessChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ->
                ForegroundTracker.onWindowStateChanged(this, e.packageName, e.className)
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> TouchTracker.onScroll()
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect("unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect("destroyed")
        super.onDestroy()
    }

    private fun disconnect(reason: String) {
        if (!connected && overlay == null) return
        connected = false
        removeOverlay()
        ForegroundTracker.reset()
        Diagnostics.log("access", "accessibility service $reason")
        ShizukuGateway.onAccessChanged()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addOverlay() {
        if (overlay != null) return
        val wm = getSystemService(WindowManager::class.java) ?: return
        val view = View(this)
        view.setOnTouchListener { _, motion ->
            val action = motion.actionMasked
            if (action == MotionEvent.ACTION_OUTSIDE || action == MotionEvent.ACTION_DOWN) {
                TouchTracker.onDown()
            }
            false
        }
        val params = WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSPARENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            title = "OneHZ touch"
        }
        val added = runCatching { wm.addView(view, params) }
        if (added.isSuccess) {
            overlay = view
            Diagnostics.inputDevice.value = "accessibility overlay (ACTION_OUTSIDE)"
        } else {
            Diagnostics.log("access", "overlay failed: ${added.exceptionOrNull()?.message}")
        }
    }

    private fun removeOverlay() {
        val view = overlay ?: return
        overlay = null
        val wm = getSystemService(WindowManager::class.java) ?: return
        runCatching { wm.removeViewImmediate(view) }
    }

    companion object {
        @Volatile
        var connected = false
            private set

        fun component(context: Context): ComponentName =
            ComponentName(context, OneHzAccessibilityService::class.java)

        /** True when the user switched the service on, even before the system binds it. */
        fun isEnabledInSettings(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            val mine = component(context)
            return enabled.split(':').any { entry ->
                ComponentName.unflattenFromString(entry) == mine
            }
        }

        /** Opens this service's page when the ROM supports it, otherwise the main list. */
        fun openSettings(context: Context) {
            val detail = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
                .putExtra(Intent.EXTRA_COMPONENT_NAME, component(context).flattenToString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val opened = runCatching { context.startActivity(detail) }.isSuccess
            if (!opened) {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        }
    }
}
