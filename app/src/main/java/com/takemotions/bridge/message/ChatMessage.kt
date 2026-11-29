package com.takemotions.bridge.message

import org.json.JSONObject
import java.time.Instant

/**
 * One LINE or Discord message, taken from the app's notification (see [ChatCapture]).
 * There is no API that lets a third-party app read your own LINE / Discord chats, so the
 * notification is the only source: what the notification carries is what we get.
 */
data class ChatMessage(
    /** "<source>:<hash>" — the same message seen in a later notification update maps to the same id. */
    val id: String,
    /** "line" | "discord" */
    val source: String,
    /** Group / channel name; empty for a one-to-one chat. */
    val conversation: String,
    val sender: String,
    val text: String,
    /** When the message was sent (the notification's own timestamp), epoch ms. */
    val date: Long,
    /** Where the text came from: "messaging" (one entry per message) / "bigtext" / "text" / "lines". */
    val via: String,
    /** Length of the notification's collapsed text and expanded text — to see whether anything was cut. */
    val notifTextLen: Int,
    val notifBigTextLen: Int,
) {
    /** Characters as a person counts them (an emoji is one). */
    val length: Int get() = text.codePointCount(0, text.length)

    /** The wire format for the glasses app (date as ISO 8601). */
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("source", source)
        .put("conversation", conversation)
        .put("sender", sender)
        .put("text", text)
        .put("date", Instant.ofEpochMilli(date).toString())
        .put(
            "capture",
            JSONObject()
                .put("via", via)
                .put("length", length)
                .put("notifTextLength", notifTextLen)
                .put("notifBigTextLength", notifBigTextLen),
        )

    /** The on-disk format (date as epoch ms). */
    fun toStoreJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("source", source)
        .put("conversation", conversation)
        .put("sender", sender)
        .put("text", text)
        .put("date", date)
        .put("via", via)
        .put("notifTextLen", notifTextLen)
        .put("notifBigTextLen", notifBigTextLen)

    companion object {
        fun fromStoreJson(o: JSONObject) = ChatMessage(
            id = o.getString("id"),
            source = o.getString("source"),
            conversation = o.optString("conversation"),
            sender = o.optString("sender"),
            text = o.optString("text"),
            date = o.optLong("date"),
            via = o.optString("via"),
            notifTextLen = o.optInt("notifTextLen", -1),
            notifBigTextLen = o.optInt("notifBigTextLen", -1),
        )
    }
}
