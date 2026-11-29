package com.takemotions.bridge.message

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The newest [KEEP] messages of each account, newest first. Kept in memory and mirrored to
 * an app-private file so the list survives a restart of the service or the phone. Older
 * ones simply drop off the end — exactly the "latest N" the glasses app shows per account.
 */
object MessageStore {
    const val KEEP = 20
    private const val FILE = "messages.json"
    private const val TAG = "MessageStore"

    private val lock = Any()
    private var loaded = false
    private var messages: List<MailMessage> = emptyList()

    /** Changes whenever the list changes; the glasses app sends it back to skip unchanged polls. */
    @Volatile var rev: Long = 0L; private set

    fun all(ctx: Context): List<MailMessage> = synchronized(lock) {
        ensureLoaded(ctx)
        messages
    }

    fun count(ctx: Context): Int = all(ctx).size

    /** Adds what is not there yet; returns how many were actually kept. */
    fun add(ctx: Context, incoming: List<MailMessage>): Int = synchronized(lock) {
        ensureLoaded(ctx)
        val known = messages.mapTo(HashSet()) { it.id }
        val fresh = incoming.filter { it.id !in known }
        if (fresh.isEmpty()) return 0
        messages = trim(messages + fresh)
        touchAndSave(ctx)
        val kept = messages.mapTo(HashSet()) { it.id }
        fresh.count { it.id in kept }
    }

    /**
     * Applies read-in-Gmail states (X-GM-MSGID → read) found for [account]'s mail. Mails
     * missing from [read] keep their last state. Returns how many changed; the list (and
     * rev) only changes when at least one did.
     */
    fun setRead(ctx: Context, account: String, read: Map<Long, Boolean>): Int = synchronized(lock) {
        ensureLoaded(ctx)
        if (read.isEmpty()) return 0
        var changed = 0
        val next = messages.map { m ->
            val now = if (m.account == account) m.gmailMsgId?.let { read[it] } else null
            if (now != null && now != m.read) {
                changed++
                m.copy(read = now)
            } else {
                m
            }
        }
        if (changed > 0) {
            messages = next
            touchAndSave(ctx)
        }
        changed
    }

    /**
     * Drops [account]'s mails that left the inbox in Gmail (archived, deleted, moved to spam;
     * X-GM-MSGIDs in [gone]). Nothing older comes back to fill the gap — the bridge only
     * ever fetches newer mail — so the list is just shorter until new mail arrives. A mail
     * moved back to the inbox gets a new inbox UID and so comes back as new. Returns how
     * many were dropped; the list (and rev) only changes when at least one was.
     */
    fun removeGone(ctx: Context, account: String, gone: Set<Long>): Int = synchronized(lock) {
        ensureLoaded(ctx)
        if (gone.isEmpty()) return 0
        val left = messages.filterNot { m -> m.account == account && m.gmailMsgId?.let { it in gone } == true }
        val removed = messages.size - left.size
        if (removed > 0) {
            messages = left
            touchAndSave(ctx)
        }
        removed
    }

    /** An account was removed: its mail goes with it. */
    fun removeAccount(ctx: Context, account: String) = synchronized(lock) {
        ensureLoaded(ctx)
        val left = messages.filterNot { it.account == account }
        if (left.size == messages.size) return
        messages = left
        touchAndSave(ctx)
    }

    fun clear(ctx: Context) = synchronized(lock) {
        ensureLoaded(ctx)
        messages = emptyList()
        touchAndSave(ctx)
    }

    /** Newest first, at most [KEEP] per account. */
    private fun trim(list: List<MailMessage>): List<MailMessage> =
        list.groupBy { it.account }
            .values.flatMap { perAccount -> perAccount.sortedByDescending { it.date }.take(KEEP) }
            .sortedByDescending { it.date }

    private fun touchAndSave(ctx: Context) {
        rev = System.currentTimeMillis()
        try {
            val o = JSONObject()
                .put("rev", rev)
                .put("messages", JSONArray(messages.map { it.toStoreJson() }))
            val f = File(ctx.filesDir, FILE)
            val tmp = File(ctx.filesDir, "$FILE.tmp")
            tmp.writeText(o.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        } catch (e: Exception) {
            Log.w(TAG, "save failed (${e.javaClass.simpleName})")
        }
    }

    private fun ensureLoaded(ctx: Context) {
        if (loaded) return
        loaded = true
        val f = File(ctx.filesDir, FILE)
        if (!f.exists()) return
        try {
            val o = JSONObject(f.readText(Charsets.UTF_8))
            val a = o.getJSONArray("messages")
            // v0.1.0 had one account and stored no account per message
            val fallback = MessagePrefs.accounts(ctx).firstOrNull()?.email.orEmpty()
            messages = trim((0 until a.length()).mapNotNull {
                try {
                    MailMessage.fromStoreJson(a.getJSONObject(it), fallback)
                } catch (_: Exception) {
                    null
                }
            })
            // A fresh rev per process start: after an update the glasses app re-reads the list
            // once instead of trusting a list it fetched from the previous version.
            rev = System.currentTimeMillis()
        } catch (e: Exception) {
            Log.w(TAG, "load failed (${e.javaClass.simpleName}) — starting empty")
            messages = emptyList()
        }
    }
}
