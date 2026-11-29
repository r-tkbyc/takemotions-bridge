package com.takemotions.bridge.core

import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.takemotions.bridge.message.ChatCapture
import com.takemotions.bridge.message.MailSync
import com.takemotions.bridge.message.MessagePrefs

/**
 * The app's one notification listener — the "Notification access" permission, shared by
 * Media and Message.
 *
 * Media only needs it as the access handle Android requires before it will list active
 * media sessions (`MediaSessionManager.getActiveSessions`); for Media it reads nothing.
 *
 * Message (moved over from Message Bridge v0.1.7, where this was GmailWatchService) uses
 * the callbacks, and only for what the user has switched on:
 *
 * 1. Gmail — a doorbell, not a reader. When the Gmail app posts (or updates) a
 *    notification, a new mail has just reached the account, so Message asks Gmail over
 *    IMAP right away instead of waiting for the 15-minute safety check. When a Gmail
 *    notification goes away (most often: the mail was opened in Gmail), it asks again so
 *    the glasses can drop the unread mark. Only WHICH app posted is looked at
 *    ([StatusBarNotification.getPackageName]); the notification's title and text are
 *    never read. The mail itself comes from IMAP.
 *
 * 2. LINE / Discord — each only while its own switch is on: their notifications ARE
 *    read, because the notification is the only place a third-party app can get those
 *    messages from (see [ChatCapture]). Notifications of every other app are ignored.
 *
 * Nothing is read while Message rests behind the old Message Bridge (see
 * [MessagePrefs.active]).
 *
 * Do not rename or move this class: Android stores the grant against the component name,
 * so a rename silently revokes "Notification access" for every user.
 */
class NotificationAccessService : NotificationListenerService() {

    companion object {
        const val GMAIL_PACKAGE = "com.google.android.gm"

        /** A short pause lets Gmail's grouped notification updates arrive as one ring. */
        private const val DEBOUNCE_MS = 2_000L

        /** Gmail clears its notification on open, then tells the server: give it a moment. */
        private const val CLEARED_DELAY_MS = 3_000L

        /** Bound by the system right now? (Some phones keep the permission but drop the binding.) */
        @Volatile var connected = false; private set

        /** The bound listener, so the app screen can ask it to read what is in the tray now. */
        @Volatile private var instance: NotificationAccessService? = null

        /** Reads the LINE / Discord notifications already in the tray. Null when not bound. */
        fun captureTray(): Int? = instance?.captureActive()
    }

    override fun onCreate() {
        super.onCreate()
        MailSync.init(this)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        instance = this
        captureActive()
    }

    override fun onListenerDisconnected() {
        connected = false
        instance = null
        // Ask to be bound again (Xiaomi and others drop the binding after updates).
        try {
            requestRebind(ComponentName(this, NotificationAccessService::class.java))
        } catch (_: Exception) {
        }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName == GMAIL_PACKAGE) {
            if (MessagePrefs.gmailActive(this)) MailSync.requestCheck(MailSync.REASON_DOORBELL, DEBOUNCE_MS)
            return
        }
        val source = ChatCapture.sourceOf(sbn.packageName) ?: return
        if (MessagePrefs.captures(this, source)) ChatCapture.capture(this, sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn ?: return
        // Read, archived or deleted in Gmail? The check looks at IMAP; a swiped-away
        // notification changes nothing. (Read = only the unread mark goes; archived or
        // deleted = the mail leaves the glasses list.)
        if (sbn.packageName == GMAIL_PACKAGE && MessagePrefs.gmailActive(this)) {
            MailSync.requestCheck(MailSync.REASON_CLEARED, CLEARED_DELAY_MS)
        }
    }

    private fun captureActive(): Int {
        if (!MessagePrefs.active(this) || !MessagePrefs.chatCaptureAny(this)) return 0
        val active = try {
            activeNotifications
        } catch (_: Exception) {
            null
        } ?: return 0
        return active.filter { sbn ->
            ChatCapture.sourceOf(sbn.packageName)?.let { MessagePrefs.captures(this, it) } == true
        }.sumOf { ChatCapture.capture(this, it) }
    }
}
