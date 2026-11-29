package com.takemotions.bridge.message

import android.content.Context
import com.takemotions.bridge.core.LoopbackServer
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Serves new Gmail to the MyMessageHub glasses app on http://127.0.0.1:8769
 * (moved over from Message Bridge v0.1.7; every answer below is unchanged).
 *
 *   GET /health          -> {"ok":true,"app":"message-bridge","version":..,"authorized":bool,
 *                            "accounts":[Account…]}      (no key needed; accounts only with the key)
 *   GET /messages?rev=R  -> {"ok":true,"rev":R2,"accounts":[Account…],"messages":[Message…]}
 *                           newest first, at most 20 per account
 *                           When R equals the current rev: {"ok":true,"rev":R,"unchanged":true,"accounts":[…]}
 *                           Also starts a background check when the last one is over a
 *                           minute old (the answer comes on the next poll).
 *   GET /check           -> {"ok":true} after starting a check right away
 *   GET /chats?rev=R     -> {"ok":true,"rev":R2,"capture":bool,"chats":[Chat…]}   (prototype, v0.1.2)
 *                           LINE / Discord messages read from their notifications, newest first,
 *                           at most 30 per app. Same "unchanged" shortcut as /messages.
 *
 *   Account = {address, state:"idle|checking|ok|error", lastCheck, lastOk (epoch ms, 0 = never), error}
 *             in the order they were added (= the order of the rows on the glasses)
 *   Message = {id, source:"gmail", account:"<address>", from:{name,address}, to:[..], cc:[..],
 *              date:"ISO 8601", subject, body (plain text), attachments:[file names],
 *              read:bool}   read = already read in Gmail itself (IMAP \Seen, v0.1.6). The bridge
 *              re-checks it on every check and right after a Gmail notification goes away;
 *              a change bumps rev like a new mail does. Since v0.1.7 a mail that left the
 *              inbox in Gmail (archived, deleted, spam) is dropped from the list on the same
 *              checks; nothing older is fetched to fill its place.
 *   Chat    = {id, source:"line|discord", conversation (group / channel, "" = one-to-one), sender,
 *              text, date:"ISO 8601", capture:{via, length, notifTextLength, notifBigTextLength}}
 *
 * Every endpoint except /health needs the header  X-Bridge-Key: <key shown in the app>
 * (401 otherwise): the mail is private, and 127.0.0.1 is reachable by any app on the
 * phone. Bound to the loopback interface only — never reachable off-device. CORS "*"
 * and Cache-Control: no-store on every response so the Even WebView can fetch it.
 */
class MessageHttpServer(
    private val appContext: Context,
    port: Int,
) : LoopbackServer(port) {

    companion object {
        const val KEY_HEADER = "x-bridge-key" // NanoHTTPD lower-cases header names
    }

    @Volatile var requests = 0L; private set
    @Volatile var rejected = 0L; private set
    @Volatile var lastAuthorizedAt = 0L; private set

    @Suppress("DEPRECATION")
    private val versionName: String = try {
        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: ""
    } catch (_: Exception) {
        ""
    }

    override fun serve(session: IHTTPSession): Response {
        if (session.method == Method.OPTIONS) {
            return cors(newFixedLengthResponse(Response.Status.NO_CONTENT, "text/plain", ""))
        }
        requests++
        val q = session.parameters.mapValues { it.value.firstOrNull() ?: "" }
        val authorized = keyMatches(session.headers[KEY_HEADER])
        if (authorized) lastAuthorizedAt = System.currentTimeMillis()
        return try {
            when (session.uri) {
                "/health" -> json(
                    JSONObject()
                        .put("ok", true)
                        .put("app", "message-bridge")
                        .put("version", versionName)
                        .put("authorized", authorized)
                        .put("accounts", if (authorized) accountsJson() else JSONArray())
                )
                "/messages" -> if (!authorized) unauthorized() else messages(q["rev"])
                "/check" -> if (!authorized) unauthorized() else {
                    // Same answer with Gmail off; there is just nothing to check.
                    if (MessagePrefs.gmailActive(appContext)) MailSync.requestCheck("glasses app")
                    json(JSONObject().put("ok", true))
                }
                "/chats" -> if (!authorized) unauthorized() else chats(q["rev"])
                else -> cors(
                    newFixedLengthResponse(Response.Status.NOT_FOUND, "application/json", "{\"error\":\"not found\"}")
                )
            }
        } catch (e: Exception) {
            cors(
                newFixedLengthResponse(
                    Response.Status.INTERNAL_ERROR, "application/json",
                    JSONObject().put("ok", false).put("error", e.javaClass.simpleName).toString(),
                )
            )
        }
    }

    private fun messages(clientRev: String?): Response {
        // With Gmail switched off the kept list is still served as is, only nothing new is fetched.
        if (MessagePrefs.gmailActive(appContext) && MailSync.isStale()) MailSync.requestCheck("glasses app")
        val list = MessageStore.all(appContext) // loads the store before rev is read
        val rev = MessageStore.rev.toString()
        if (clientRev == rev) {
            return json(
                JSONObject().put("ok", true).put("rev", rev).put("unchanged", true).put("accounts", accountsJson())
            )
        }
        return json(
            JSONObject()
                .put("ok", true)
                .put("rev", rev)
                .put("accounts", accountsJson())
                .put("messages", JSONArray(list.map { it.toJson() }))
        )
    }

    private fun chats(clientRev: String?): Response {
        val list = ChatStore.all(appContext) // loads the store before rev is read
        val rev = ChatStore.rev.toString()
        val o = JSONObject().put("ok", true).put("rev", rev).put("capture", MessagePrefs.chatCaptureAny(appContext))
        if (clientRev == rev) return json(o.put("unchanged", true))
        return json(o.put("chats", JSONArray(list.map { it.toJson() })))
    }

    private fun accountsJson(): JSONArray = JSONArray(MessagePrefs.accounts(appContext).map { a ->
        val s = MailSync.status(a.email)
        JSONObject()
            .put("address", a.email)
            .put("state", s.state.name.lowercase())
            .put("lastCheck", s.lastCheck)
            .put("lastOk", s.lastOk)
            .put("error", s.error ?: JSONObject.NULL)
    })

    private fun keyMatches(given: String?): Boolean {
        if (given.isNullOrBlank()) return false
        return MessageDigest.isEqual(
            normalizeKey(given).toByteArray(Charsets.UTF_8),
            normalizeKey(MessagePrefs.accessKey(appContext)).toByteArray(Charsets.UTF_8),
        )
    }

    /** Hyphens, spaces and case don't matter (the key may be typed by hand). */
    private fun normalizeKey(k: String): String = k.filter { it.isLetterOrDigit() }.lowercase()

    private fun unauthorized(): Response {
        rejected++
        return cors(
            newFixedLengthResponse(
                Response.Status.UNAUTHORIZED, "application/json",
                JSONObject().put("ok", false).put("error", "unauthorized").toString(),
            )
        )
    }

    private fun json(o: JSONObject): Response =
        cors(newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", o.toString()))

    private fun cors(r: Response): Response {
        r.addHeader("Access-Control-Allow-Origin", "*")
        r.addHeader("Access-Control-Allow-Methods", "GET, OPTIONS")
        // A wildcard here would not cover a custom header in every browser; name it.
        r.addHeader("Access-Control-Allow-Headers", "X-Bridge-Key, Content-Type")
        r.addHeader("Access-Control-Allow-Private-Network", "true")
        r.addHeader("Access-Control-Max-Age", "600")
        r.addHeader("Cache-Control", "no-store")
        return r
    }
}
