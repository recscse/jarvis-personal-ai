package com.jarvis.app.messages

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.jarvis.core.messages.InboundMessage

/**
 * Lets JARVIS read notifications when the owner turns on "notification access" in Android settings. It only copies the
 * title, text and app name of ordinary notifications into [NotificationStore] (memory only); it never acts on them,
 * never logs their content and ignores JARVIS's own and ongoing notifications.
 */
class JarvisNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        NotificationStore.listenerConnected = true
    }

    override fun onListenerDisconnected() {
        NotificationStore.listenerConnected = false
        NotificationStore.clear()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val notification = sbn.notification ?: return
        if (notification.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_GROUP_SUMMARY) != 0) return
        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString().orEmpty().trim()
        if (text.isEmpty()) return
        val appName = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        }.getOrDefault(sbn.packageName)
        // "WhatsApp, Mom" reads naturally; with no title only the app name is spoken.
        val sender = if (title.isEmpty()) appName else "$appName, $title"
        NotificationStore.add(InboundMessage(sender, text, sbn.postTime, source = "notification"))
    }
}
