package com.example.watch

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Catches notifications (WhatsApp, SMS, Gmail, ...) and forwards the allowed ones to the watch. */
class NotifListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification
        val e = n.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = (e.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""

        // Music player controls -> "now playing" screen
        if (n.category == Notification.CATEGORY_TRANSPORT) {
            WatchService.instance?.sendMusic(title, text)
            return
        }
        if (n.category == Notification.CATEGORY_CALL) return          // calls handled by WatchService
        if (sbn.isOngoing) return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (title.isEmpty() && text.isEmpty()) return

        val app = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (_: Exception) { sbn.packageName }

        Store.noteApp(this, sbn.packageName, app)                     // so it shows up in the app's filter list
        if (Store.isBlocked(this, sbn.packageName)) return

        WatchService.instance?.sendNotif(app, title, text)
    }
}
