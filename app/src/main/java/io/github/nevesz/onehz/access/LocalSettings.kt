package io.github.nevesz.onehz.access

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import io.github.nevesz.onehz.BuildConfig
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-process replacement for the old Shizuku UserService settings calls.
 *
 * WRITE_SECURE_SETTINGS is granted once over ADB and survives reboots and turning Developer
 * options off. It covers the Secure and Global tables, which is everything the HyperOS route
 * uses. Non-public System keys (Samsung's peak/min pair, the AOD brightness key) stay
 * shell-only: Android throws for normal apps, so those writes fail closed here.
 *
 * The allowlists are the same ones the privileged service enforced, so this can never become
 * a generic settings writer.
 */
object LocalSettings {

    /** The one-time grant, built from the real application ID (debug/release agree). */
    val GRANT_COMMAND: String =
        "adb shell pm grant ${BuildConfig.APPLICATION_ID} android.permission.WRITE_SECURE_SETTINGS"

    private const val AOD_BRIGHTNESS_KEY = "debug_aod_brightness"

    private val SECURE_MODE_KEYS = setOf("refresh_rate_mode", "refresh_rate_mode_cover")
    private val RATE_KEYS = setOf("min_refresh_rate", "peak_refresh_rate")
    private val SECURE_RATE_KEYS = setOf("miui_refresh_rate", "user_refresh_rate")
    private val GLOBAL_KEYS = setOf(
        "pms_settings_refresh_rate_enabled",
        "pms_settings_refresh_rate_cover_enabled",
        "psm_refresh_rate_tag",
        "psm_refresh_rate_cover_tag",
        "restricted_device_performance"
    )

    private val writes = AtomicInteger(0)

    @Volatile
    private var resolver: ContentResolver? = null

    fun init(context: Context) {
        resolver = context.applicationContext.contentResolver
    }

    fun writeCount(): Int = writes.get()

    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    // ------------------------------------------------------------------ Secure: modes

    fun writeSecureMode(key: String, value: Int): Boolean {
        if (key !in SECURE_MODE_KEYS || value !in 0..2) return false
        return putSecure(key, value.toString())
    }

    fun readSecureMode(key: String): Int =
        if (key in SECURE_MODE_KEYS) getSecure(key)?.toIntOrNull() ?: -1 else -1

    // ------------------------------------------------------------------ Secure: HyperOS cap

    fun readSecureSetting(key: String): String {
        if (key !in SECURE_RATE_KEYS) return ""
        return getSecure(key).orEmpty()
    }

    fun writeSecureSetting(key: String, value: String): Boolean {
        if (key !in SECURE_RATE_KEYS) return false
        val safe = value.toIntOrNull()?.takeIf { it in 1..240 }?.toString() ?: return false
        if (!putSecure(key, safe)) return false
        return getSecure(key) == safe
    }

    fun deleteSecureSetting(key: String): Boolean {
        if (key !in SECURE_RATE_KEYS) return false
        return delete(Settings.Secure.CONTENT_URI, "DELETE_secure", key) || putSecure(key, null)
    }

    // ------------------------------------------------------------------ Global

    fun writeGlobalString(key: String, value: String): Boolean {
        if (key !in GLOBAL_KEYS) return false
        val cr = resolver ?: return false
        val ok = runCatching { Settings.Global.putString(cr, key, value) }.getOrDefault(false)
        if (!ok) return false
        writes.incrementAndGet()
        return readGlobalString(key) == value
    }

    fun readGlobalString(key: String): String {
        if (key !in GLOBAL_KEYS) return ""
        val cr = resolver ?: return ""
        return runCatching { Settings.Global.getString(cr, key) }.getOrNull().orEmpty()
    }

    // ------------------------------------------------------------------ System (Samsung)

    fun readSystemRate(key: String): String {
        if (key !in RATE_KEYS) return ""
        return getSystem(key).orEmpty()
    }

    /** Non-public System keys throw for normal apps; kept so the Samsung route fails closed. */
    fun writeSystemRate(key: String, value: String): Boolean {
        if (key !in RATE_KEYS) return false
        val safe = value.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }?.toString()
            ?: return false
        return putSystem(key, safe)
    }

    fun deleteSystemRate(key: String): Boolean {
        if (key !in RATE_KEYS) return false
        return delete(Settings.System.CONTENT_URI, "DELETE_system", key)
    }

    fun writeAodBrightness(value: Int): Boolean {
        if (value !in 0..255) return false
        return putSystem(AOD_BRIGHTNESS_KEY, value.toString())
    }

    fun clearAodBrightness(): Boolean =
        delete(Settings.System.CONTENT_URI, "DELETE_system", AOD_BRIGHTNESS_KEY)

    fun readAodBrightness(): Int = getSystem(AOD_BRIGHTNESS_KEY)?.toIntOrNull() ?: -1

    fun describe(): String {
        val secure = SECURE_RATE_KEYS.joinToString(" · ") { "$it=${getSecure(it) ?: "null"}" }
        val peak = getSystem("peak_refresh_rate") ?: "null"
        val min = getSystem("min_refresh_rate") ?: "null"
        return "$secure · peak=$peak · min=$min"
    }

    // ------------------------------------------------------------------ helpers

    /**
     * SettingsProvider's own delete call (the same one `settings delete` uses). It needs the
     * same permission as a write, so a restore can remove a key that was unset before.
     */
    private fun delete(uri: Uri, method: String, key: String): Boolean {
        val cr = resolver ?: return false
        val ok = runCatching { cr.call(uri, method, key, Bundle()) }.isSuccess
        if (ok) writes.incrementAndGet()
        return ok
    }

    private fun getSecure(key: String): String? {
        val cr = resolver ?: return null
        return runCatching { Settings.Secure.getString(cr, key) }.getOrNull()
            ?.takeIf { it.isNotBlank() && it != "null" }
    }

    private fun putSecure(key: String, value: String?): Boolean {
        val cr = resolver ?: return false
        val ok = runCatching { Settings.Secure.putString(cr, key, value) }.getOrDefault(false)
        if (ok) writes.incrementAndGet()
        return ok
    }

    private fun getSystem(key: String): String? {
        val cr = resolver ?: return null
        return runCatching { Settings.System.getString(cr, key) }.getOrNull()
            ?.takeIf { it.isNotBlank() && it != "null" }
    }

    private fun putSystem(key: String, value: String?): Boolean {
        val cr = resolver ?: return false
        val ok = runCatching { Settings.System.putString(cr, key, value) }.getOrDefault(false)
        if (ok) writes.incrementAndGet()
        return ok
    }
}
