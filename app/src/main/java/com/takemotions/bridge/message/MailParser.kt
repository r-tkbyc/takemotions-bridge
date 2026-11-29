package com.takemotions.bridge.message

import jakarta.mail.Address
import jakarta.mail.Message
import jakarta.mail.Multipart
import jakarta.mail.Part
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeUtility
import org.eclipse.angus.mail.gimap.GmailMessage

/**
 * Turns one IMAP message into a [MailMessage]: headers, the body as plain text (the
 * text/plain part when there is one, otherwise the HTML converted), and attachment file
 * names. Attachment contents are never downloaded.
 */
object MailParser {

    /** Longer bodies are cut here; the glasses app pages through what remains. */
    const val BODY_MAX_CHARS = 20_000
    private const val MAX_DEPTH = 8

    private class Collected {
        var plain: String? = null
        var html: String? = null
        val attachments = mutableListOf<String>()
    }

    fun parse(msg: GmailMessage, account: String): MailMessage {
        // EXAMINE (read-only) already keeps Gmail from marking it read; PEEK makes sure.
        msg.peek = true
        return parse(msg, "gmail:$account:${java.lang.Long.toUnsignedString(msg.msgId)}", account)
    }

    /** Everything but the Gmail id lookup — separate so tests can feed plain MIME messages. */
    internal fun parse(msg: Message, id: String, account: String): MailMessage {
        val c = Collected()
        walk(msg, c, 0)
        val body = when {
            c.plain != null -> tidy(c.plain!!)
            c.html != null -> HtmlText.toText(c.html!!)
            else -> ""
        }.let { if (it.length > BODY_MAX_CHARS) it.take(BODY_MAX_CHARS).trimEnd() + "\n\n(…)" else it }

        val date = (msg.receivedDate ?: msg.sentDate)?.time ?: System.currentTimeMillis()
        return MailMessage(
            id = id,
            source = "gmail",
            account = account,
            from = addresses { msg.from }.firstOrNull() ?: MailAddress("", ""),
            to = addresses { msg.getRecipients(Message.RecipientType.TO) },
            cc = addresses { msg.getRecipients(Message.RecipientType.CC) },
            date = date,
            subject = safe { msg.subject }?.trim().orEmpty(),
            body = body,
            attachments = c.attachments,
        )
    }

    private fun walk(part: Part, c: Collected, depth: Int) {
        if (depth > MAX_DEPTH) return
        val fileName = safe { part.fileName }?.let { decode(it) }
        val isAttachment = Part.ATTACHMENT.equals(safe { part.disposition }, ignoreCase = true)

        when {
            safe { part.isMimeType("multipart/*") } == true -> {
                val mp = safe { part.content } as? Multipart ?: return
                for (i in 0 until mp.count) walk(mp.getBodyPart(i), c, depth + 1)
            }
            isAttachment || (fileName != null && safe { part.isMimeType("text/*") } != true) ->
                c.attachments += fileName ?: "(attachment)"
            safe { part.isMimeType("message/rfc822") } == true ->
                c.attachments += fileName ?: "(forwarded message)"
            safe { part.isMimeType("text/plain") } == true ->
                if (c.plain == null) c.plain = textOf(part)
            safe { part.isMimeType("text/html") } == true ->
                if (c.html == null) c.html = textOf(part)
            // Inline images and the like: nothing for a text display.
        }
    }

    /** Decoded text of a text/ part; falls back to UTF-8 when the declared charset is unknown. */
    private fun textOf(part: Part): String? =
        safe { part.content as? String } ?: safe { part.inputStream.use { String(it.readBytes(), Charsets.UTF_8) } }

    private fun addresses(get: () -> Array<Address>?): List<MailAddress> =
        (safe(get) ?: emptyArray()).mapNotNull { a ->
            (a as? InternetAddress)?.let { MailAddress(it.personal?.trim().orEmpty(), it.address.orEmpty()) }
        }

    private fun decode(s: String): String = safe { MimeUtility.decodeText(s) } ?: s

    /** Header and MIME accessors throw on malformed mail; one bad field must not lose the message. */
    private inline fun <T> safe(block: () -> T): T? = try {
        block()
    } catch (_: Exception) {
        null
    }

    /** Line endings, trailing spaces and runs of blank lines — shared with HtmlText. */
    fun tidy(text: String): String =
        text.replace("\r\n", "\n").replace('\r', '\n').replace(' ', ' ')
            .lines().joinToString("\n") { it.trimEnd() }
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
}
