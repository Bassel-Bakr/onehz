package io.github.nevesz.onehz.access

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService

/**
 * Exists only so OneHZ may read MediaSessions (playing/paused) for video mode.
 *
 * Android ties MediaSessionManager.getActiveSessions() to an *enabled* notification listener,
 * not a bound one. So the listener unbinds itself as soon as it connects: OneHZ never
 * receives a single notification, and the permission keeps working.
 */
class MediaAccessService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching { requestUnbind() }
    }

    companion object {
        fun component(context: Context): ComponentName =
            ComponentName(context, MediaAccessService::class.java)

        fun isGranted(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return false
            return runCatching {
                manager.isNotificationListenerAccessGranted(component(context))
            }.getOrDefault(false)
        }

        fun openSettings(context: Context) {
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(
                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    component(context).flattenToString()
                )
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val opened = runCatching { context.startActivity(detail) }.isSuccess
            if (!opened) {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        }
    }
}
