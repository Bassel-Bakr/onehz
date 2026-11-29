package io.github.nevesz.onehz.access

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.LruCache

/**
 * Foreground app from accessibility window-state events, replacing the task-stack listener.
 *
 * Only events whose class is a real Activity count. Dialogs, popups, the keyboard and the
 * notification shade also send window-state events, but none of them is an Activity, so they
 * never change the foreground app. The check needs no window content, only the event's
 * package and class names.
 */
object ForegroundTracker {

    @Volatile
    var current: String? = null
        private set

    @Volatile
    private var listener: ((String) -> Unit)? = null

    /** component -> is an Activity. Bounded; both answers are cached. */
    private val activityCache = LruCache<String, Boolean>(256)

    fun setListener(onChange: ((String) -> Unit)?) {
        listener = onChange
    }

    val listening: Boolean
        get() = listener != null

    fun onWindowStateChanged(context: Context, packageName: CharSequence?, className: CharSequence?) {
        val pkg = packageName?.toString()?.takeIf { it.isNotBlank() } ?: return
        val cls = className?.toString()?.takeIf { it.isNotBlank() } ?: return
        if (!isActivity(context, pkg, cls)) return
        if (pkg == current) return
        current = pkg
        listener?.invoke(pkg)
    }

    fun reset() {
        current = null
    }

    private fun isActivity(context: Context, pkg: String, cls: String): Boolean {
        val key = "$pkg/$cls"
        activityCache.get(key)?.let { return it }
        val component = ComponentName(pkg, cls)
        val found = runCatching {
            val pm = context.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getActivityInfo(component, PackageManager.ComponentInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getActivityInfo(component, 0)
            }
        }.isSuccess
        activityCache.put(key, found)
        return found
    }
}
