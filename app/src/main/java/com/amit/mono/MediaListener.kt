package com.amit.mono

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Lets Mono see the active media sessions (song, artist, play buttons) for the
 * music panel and, when the quiet inbox is on, moves notifications from
 * messages, games, email and Google apps out of the shade and into Mono's inbox.
 * Calls, alarms and sign-in codes are never touched.
 */
class MediaListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        if (!Inbox.on(this)) return
        // Pick up what was already waiting in the shade.
        try { activeNotifications?.forEach { take(it) } } catch (_: Exception) {}
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || !Inbox.on(this)) return
        try { take(sbn) } catch (_: Exception) {}
    }

    private fun take(sbn: StatusBarNotification) {
        val cat = Inbox.categorize(this, sbn) ?: return
        val n = sbn.notification
        // A group summary ("3 new messages") only goes away; the messages themselves are kept.
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) == 0) {
            val (title, text) = Inbox.texts(n)
            if (title.isNotBlank() || text.isNotBlank()) {
                Inbox.add(this, Inbox.Item(sbn.key, sbn.packageName, cat, title, text, sbn.postTime))
                n.contentIntent?.let { Inbox.taps[sbn.key] = it }
            }
        }
        cancelNotification(sbn.key)
    }
}
