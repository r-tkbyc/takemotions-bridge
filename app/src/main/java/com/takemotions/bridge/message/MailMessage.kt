package com.takemotions.bridge.message

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

data class MailAddress(val name: String, val address: String) {
    fun toJson(): JSONObject = JSONObject().put("name", name).put("address", address)

    companion object {
        fun fromJson(o: JSONObject) = MailAddress(o.optString("name"), o.optString("address"))
    }
}

/**
 * One message as the glasses app receives it. The JSON shape matches MyMessageHub's
 * `Message` type (apps/my-message-hub/inbox/types.ts) — keep the two in step.
 */
data class MailMessage(
    /** Stable across folders and sessions: "gmail:<account>:<X-GM-MSGID>". */
    val id: String,
    val source: String,
    /** The Gmail account it was delivered to (lower-case address) — one row per account on the glasses. */
    val account: String,
    val from: MailAddress,
    val to: List<MailAddress>,
    val cc: List<MailAddress>,
    /** When Gmail received it (IMAP INTERNALDATE), epoch ms. */
    val date: Long,
    val subject: String,
    /** Plain text; HTML-only mails are converted (see HtmlText). */
    val body: String,
    /** File names only — attachment contents are never downloaded. */
    val attachments: List<String>,
    /**
     * Read in Gmail itself (IMAP \Seen, as last seen by the bridge). Only ever looked at —
     * the bridge never sets or clears it. Lets the glasses drop the unread mark for mail
     * already read on the phone or the PC.
     */
    val read: Boolean = false,
) {
    /** The X-GM-MSGID part of [id], or null when the id isn't a Gmail one. */
    val gmailMsgId: Long?
        get() = msgIdOf(id)

    /** The wire format for the glasses app (date as ISO 8601). */
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("source", source)
        .put("account", account)
        .put("from", from.toJson())
        .put("to", JSONArray(to.map { it.toJson() }))
        .put("cc", JSONArray(cc.map { it.toJson() }))
        .put("date", Instant.ofEpochMilli(date).toString())
        .put("subject", subject)
        .put("body", body)
        .put("attachments", JSONArray(attachments))
        .put("read", read)

    /** The on-disk format (date as epoch ms). */
    fun toStoreJson(): JSONObject = toJson().put("date", date)

    companion object {
        /** [fallbackAccount] fills in v0.1.0 entries, which predate multiple accounts. */
        fun fromStoreJson(o: JSONObject, fallbackAccount: String): MailMessage {
            val account = o.optString("account").ifEmpty { fallbackAccount }
            val id = o.getString("id")
            return MailMessage(
                // v0.1.0 ids were "gmail:<msgid>"; add the account like current ones
                id = if (id.count { it == ':' } == 1) id.replaceFirst(":", ":$account:") else id,
                source = o.optString("source", "gmail"),
                account = account,
                from = MailAddress.fromJson(o.getJSONObject("from")),
                to = addresses(o.optJSONArray("to")),
                cc = addresses(o.optJSONArray("cc")),
                date = o.optLong("date"),
                subject = o.optString("subject"),
                body = o.optString("body"),
                attachments = (0 until (o.optJSONArray("attachments")?.length() ?: 0))
                    .map { o.getJSONArray("attachments").getString(it) },
                read = o.optBoolean("read", false),
            )
        }

        /** "gmail:<account>:<X-GM-MSGID>" → the X-GM-MSGID (an unsigned 64-bit number), else null. */
        fun msgIdOf(id: String): Long? {
            if (!id.startsWith("gmail:")) return null
            val tail = id.substringAfterLast(':')
            return try {
                java.lang.Long.parseUnsignedLong(tail)
            } catch (_: NumberFormatException) {
                null
            }
        }

        private fun addresses(a: JSONArray?): List<MailAddress> =
            if (a == null) emptyList() else (0 until a.length()).map { MailAddress.fromJson(a.getJSONObject(it)) }
    }
}
