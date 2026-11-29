package com.takemotions.bridge.message

import android.app.Notification
import android.content.Context
import android.os.Bundle
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import java.security.MessageDigest

/**
 * Reads LINE and Discord messages out of their notifications (only while the user has
 * turned this on — see [MessagePrefs.captures]). Neither service offers an API for reading
 * your own chats, so the notification is the only source.
 *
 * Chat apps use Android's "messaging style": the notification carries the last few
 * messages one by one (sender, text, time). Each is stored as its own entry, so a burst of
 * messages that the app later folds into "5 new messages" is still kept message by message.
 * Apps that don't use that style fall back to the expanded text, then the collapsed text.
 *
 * Nothing from any other app is read. Message text is never written to the log.
 */
object ChatCapture {

    private val SOURCES = mapOf(
        "jp.naver.line.android" to "line",
        "com.discord" to "discord",
    )

    /**
     * LINE posts a stand-in notification ~0.4 s before the real one, with no message in it
     * (seen on a Xiaomi phone, 2026-11-15). Dropped so it never reaches the list.
     */
    private val LINE_PLACEHOLDERS = setOf("新着メッセージがあります。", "新着メッセージがあります", "You have a new message.")

    private fun isPlaceholder(source: String, text: String): Boolean =
        source == "line" && text in LINE_PLACEHOLDERS

    fun sourceOf(pkg: String?): String? = SOURCES[pkg]

    fun label(source: String): String = when (source) {
        "line" -> "LINE"
        "discord" -> "Discord"
        else -> source
    }

    /** What the last notification looked like — shown on the app screen while testing. */
    @Volatile var lastEvent: String? = null; private set

    /** Returns how many new messages were kept. */
    fun capture(ctx: Context, sbn: StatusBarNotification): Int {
        val source = sourceOf(sbn.packageName) ?: return 0
        val n = sbn.notification ?: return 0
        val name = label(source)
        val flags = n.flags
        // The folded "N new messages" summary repeats its children; calls and "running" banners carry no message.
        if (flags and Notification.FLAG_GROUP_SUMMARY != 0) return 0
        if (sbn.isOngoing || flags and Notification.FLAG_FOREGROUND_SERVICE != 0) return 0
        val extras = n.extras ?: Bundle.EMPTY

        val textLen = extras.getCharSequence(Notification.EXTRA_TEXT)?.let { cpLen(it) } ?: -1
        val bigLen = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.let { cpLen(it) } ?: -1
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val postTime = if (n.`when` > 0) n.`when` else sbn.postTime

        val style = try {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        } catch (_: Exception) {
            null
        }

        val found = mutableListOf<ChatMessage>()
        if (style != null && style.messages.isNotEmpty()) {
            val convo = style.conversationTitle?.toString().orEmpty().trim()
            for (m in style.messages) {
                val text = m.text?.toString().orEmpty().trim()
                if (text.isEmpty() || isPlaceholder(source, text)) continue
                val sender = m.person?.name?.toString().orEmpty().trim()
                    .ifEmpty { style.user.name?.toString().orEmpty().trim() }
                    .ifEmpty { title }
                val time = if (m.timestamp > 0) m.timestamp else postTime
                found += ChatMessage(
                    id = "$source:" + hash(convo, sender, time.toString(), text),
                    source = source,
                    conversation = convo,
                    sender = sender,
                    text = text,
                    date = time,
                    via = "messaging",
                    notifTextLen = textLen,
                    notifBigTextLen = bigLen,
                )
            }
        } else {
            val big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty().trim()
            val small = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
            val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                ?.joinToString("\n") { it.toString() }.orEmpty().trim()
            val (text, via) = when {
                big.isNotEmpty() -> big to "bigtext"
                small.isNotEmpty() -> small to "text"
                lines.isNotEmpty() -> lines to "lines"
                else -> "" to ""
            }
            if (text.isNotEmpty() && !isPlaceholder(source, text)) {
                found += ChatMessage(
                    // sbn.key is stable for one notification; the text tells its updates apart
                    id = "$source:" + hash(sbn.key, text),
                    source = source,
                    conversation = "",
                    sender = title,
                    text = text,
                    date = postTime,
                    via = via,
                    notifTextLen = textLen,
                    notifBigTextLen = bigLen,
                )
            }
        }

        val added = if (found.isEmpty()) 0 else ChatStore.add(ctx, found)
        lastEvent = buildString {
            append("$name notification: ")
            when {
                found.isEmpty() -> append("no message text")
                else -> {
                    append("${found.size} message${if (found.size == 1) "" else "s"} (${found.first().via})")
                    append(", $added new")
                }
            }
        }
        return added
    }

    private fun cpLen(cs: CharSequence): Int = Character.codePointCount(cs, 0, cs.length)

    private fun hash(vararg parts: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        for (p in parts) {
            md.update(p.toByteArray(Charsets.UTF_8))
            md.update(0)
        }
        return md.digest().take(10).joinToString("") { "%02x".format(it) }
    }
}
