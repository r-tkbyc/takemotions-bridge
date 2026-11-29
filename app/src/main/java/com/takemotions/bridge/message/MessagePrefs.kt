package com.takemotions.bridge.message

import android.content.Context
import com.takemotions.bridge.core.BridgeService
import com.takemotions.bridge.core.Prefs
import com.takemotions.bridge.core.ServeState
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

/**
 * One Gmail account. [passwordEnc] is the app password encrypted by [PasswordVault].
 * [uidValidity] / [lastUid] are the "new mail" cursor: mail with a UID above lastUid (in
 * the same UIDVALIDITY) counts as new; -1 = not set yet, so the next check only records
 * where the inbox is now (see GmailClient.fetchNew).
 */
data class Account(
    val email: String,
    val passwordEnc: String,
    val uidValidity: Long = -1L,
    val lastUid: Long = -1L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("email", email)
        .put("passwordEnc", passwordEnc)
        .put("uidValidity", uidValidity)
        .put("lastUid", lastUid)

    companion object {
        fun fromJson(o: JSONObject) = Account(
            email = o.getString("email"),
            passwordEnc = o.getString("passwordEnc"),
            uidValidity = o.optLong("uidValidity", -1L),
            lastUid = o.optLong("lastUid", -1L),
        )
    }
}

/**
 * The Message feature's own settings and small state — moved over from Message Bridge
 * v0.1.7 — kept in their own SharedPreferences file (app-private, no backup). App
 * passwords are stored only in encrypted form (see [PasswordVault]).
 *
 * The parent switch (Message on/off) lives in [Prefs] with the other feature switches,
 * because [BridgeService] reads it. The three source switches here only take effect
 * while the parent is on, and all start off: Gmail, LINE and Discord are each read only
 * when the user has turned that one on.
 */
object MessagePrefs {
    /** The glasses' top screen has room for 5 rows: 3 Gmail accounts + LINE + Discord. */
    const val MAX_ACCOUNTS = 3

    const val SOURCE_LINE = "line"
    const val SOURCE_DISCORD = "discord"

    private const val NAME = "message_prefs"
    private const val KEY_GMAIL = "source_gmail"
    private const val KEY_LINE = "source_line"
    private const val KEY_DISCORD = "source_discord"
    private const val KEY_ACCOUNTS = "accounts"
    private const val KEY_ACCESS_KEY = "access_key"

    private val lock = Any()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    // ---- Source switches ------------------------------------------------------------

    fun gmailEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_GMAIL, false)
    fun setGmailEnabled(ctx: Context, value: Boolean) = prefs(ctx).edit().putBoolean(KEY_GMAIL, value).apply()

    fun lineEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_LINE, false)
    fun setLineEnabled(ctx: Context, value: Boolean) = prefs(ctx).edit().putBoolean(KEY_LINE, value).apply()

    fun discordEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_DISCORD, false)
    fun setDiscordEnabled(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_DISCORD, value).apply()

    /** "line" / "discord" (the ids [ChatCapture] uses). */
    fun sourceEnabled(ctx: Context, source: String): Boolean = when (source) {
        SOURCE_LINE -> lineEnabled(ctx)
        SOURCE_DISCORD -> discordEnabled(ctx)
        else -> false
    }

    /**
     * The `capture` flag of /chats: true while LINE or Discord is being read. One flag for
     * both, as in Message Bridge (My Message Hub shows "turn capture on" when it is false).
     */
    fun chatCaptureAny(ctx: Context): Boolean = lineEnabled(ctx) || discordEnabled(ctx)

    // ---- Is the feature actually working right now? -----------------------------------

    /**
     * Message is on and not resting. While the old Message Bridge still holds :8769 this
     * app's Message rests (see [BridgeService]): it then reads no notification and asks
     * Gmail nothing, so the old bridge stays the only one doing either.
     */
    fun active(ctx: Context): Boolean =
        Prefs.messageEnabled(ctx) && BridgeService.message.state != ServeState.PORT_BUSY

    fun gmailActive(ctx: Context): Boolean = active(ctx) && gmailEnabled(ctx)

    fun captures(ctx: Context, source: String): Boolean = active(ctx) && sourceEnabled(ctx, source)

    // ---- Gmail accounts ---------------------------------------------------------

    /** Addresses are compared without case or surrounding spaces. */
    fun normalizeEmail(raw: String): String = raw.trim().lowercase()

    /** Google shows app passwords as "abcd efgh ijkl mnop"; IMAP wants them without spaces. */
    fun normalizePassword(raw: String): String = raw.filterNot { it.isWhitespace() }

    /** In the order they were added (= the order of the rows on the glasses). */
    fun accounts(ctx: Context): List<Account> = synchronized(lock) {
        val raw = prefs(ctx).getString(KEY_ACCOUNTS, null) ?: return emptyList()
        try {
            val a = JSONArray(raw)
            (0 until a.length()).map { Account.fromJson(a.getJSONObject(it)) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun account(ctx: Context, email: String): Account? =
        accounts(ctx).firstOrNull { it.email == normalizeEmail(email) }

    fun isConfigured(ctx: Context): Boolean = accounts(ctx).isNotEmpty()

    /** Decrypted app password, or null if there is none (or it can no longer be decrypted). */
    fun password(ctx: Context, email: String): String? =
        account(ctx, email)?.let { PasswordVault.decrypt(it.passwordEnc) }

    /**
     * Adds a new account (cursor unset) or replaces the password of an existing one
     * (cursor kept). Returns true when the account is new.
     */
    fun saveAccount(ctx: Context, email: String, password: String): Boolean = synchronized(lock) {
        val e = normalizeEmail(email)
        val list = accounts(ctx).toMutableList()
        val idx = list.indexOfFirst { it.email == e }
        val enc = PasswordVault.encrypt(password)
        if (idx >= 0) list[idx] = list[idx].copy(passwordEnc = enc) else list += Account(e, enc)
        write(ctx, list)
        idx < 0
    }

    fun removeAccount(ctx: Context, email: String) = synchronized(lock) {
        write(ctx, accounts(ctx).filterNot { it.email == normalizeEmail(email) })
    }

    fun setCursor(ctx: Context, email: String, uidValidity: Long, lastUid: Long) = synchronized(lock) {
        write(ctx, accounts(ctx).map {
            if (it.email == normalizeEmail(email)) it.copy(uidValidity = uidValidity, lastUid = lastUid) else it
        })
    }

    private fun write(ctx: Context, list: List<Account>) {
        prefs(ctx).edit().putString(KEY_ACCOUNTS, JSONArray(list.map { it.toJson() }).toString()).apply()
    }

    // ---- Key the glasses app must present ------------------------------------------

    /** Created on first use; the glasses app sends it as the X-Bridge-Key header. */
    fun accessKey(ctx: Context): String {
        prefs(ctx).getString(KEY_ACCESS_KEY, null)?.let { return it }
        return newAccessKey(ctx)
    }

    fun newAccessKey(ctx: Context): String {
        val key = randomKey()
        prefs(ctx).edit().putString(KEY_ACCESS_KEY, key).apply()
        return key
    }

    /** 20 characters from an unambiguous alphabet (100 bits), shown as xxxx-xxxx-xxxx-xxxx-xxxx. */
    private fun randomKey(): String {
        val alphabet = "abcdefghjkmnpqrstuvwxyz23456789"
        val rnd = SecureRandom()
        return (0 until 20).joinToString("") { alphabet[rnd.nextInt(alphabet.length)].toString() }
            .chunked(4).joinToString("-")
    }
}
