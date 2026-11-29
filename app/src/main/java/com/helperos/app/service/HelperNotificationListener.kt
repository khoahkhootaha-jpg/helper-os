package com.helperos.app.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.helperos.app.model.NotificationSummary
import java.util.Collections

class HelperNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        syncActiveNotifications()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (instance === this) instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        syncActiveNotifications()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        syncActiveNotifications()
    }

    fun syncActiveNotifications() {
        val current = try {
            activeNotifications?.toList().orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        val pm = packageManager
        val list = current.take(25).mapNotNull { sbn ->
            val extras = sbn.notification?.extras ?: return@mapNotNull null
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            if (title.isEmpty() && text.isEmpty()) return@mapNotNull null
            val appName = try {
                val ai = pm.getApplicationInfo(sbn.packageName, 0)
                pm.getApplicationLabel(ai).toString()
            } catch (_: PackageManager.NameNotFoundException) {
                sbn.packageName
            }
            NotificationSummary(
                packageName = sbn.packageName,
                appName = appName,
                title = title,
                text = text,
                postedAt = sbn.postTime
            )
        }
        synchronized(cachedNotifications) {
            cachedNotifications.clear()
            cachedNotifications.addAll(list)
        }
    }

    companion object {
        @Volatile
        private var instance: HelperNotificationListener? = null
        private val cachedNotifications = Collections.synchronizedList(mutableListOf<NotificationSummary>())

        fun isEnabled(context: Context): Boolean {
            val cn = ComponentName(context, HelperNotificationListener::class.java)
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            return flat?.contains(cn.flattenToString()) == true
        }

        fun getRecent(limit: Int = 5): List<NotificationSummary> {
            instance?.syncActiveNotifications()
            synchronized(cachedNotifications) {
                return cachedNotifications.take(limit)
            }
        }

        fun clearAllDismissible(): Boolean {
            val svc = instance ?: return false
            return try {
                svc.cancelAllNotifications()
                true
            } catch (_: Exception) {
                false
            }
        }
    }
}
