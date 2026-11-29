package com.takemotions.bridge.message

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The newest [KEEP] LINE / Discord messages of each app, newest first — the chat
 * counterpart of [MessageStore], mirrored to an app-private file so it survives a restart.
 */
object ChatStore {
    const val KEEP = 30
    private const val FILE = "chats.json"
    private const val TAG = "ChatStore"

    private val lock = Any()
    private var loaded = false
    private var chats: List<ChatMessage> = emptyList()

    /** Changes whenever the list changes. */
    @Volatile var rev: Long = 0L; private set

    fun all(ctx: Context): List<ChatMessage> = synchronized(lock) {
        ensureLoaded(ctx)
        chats
    }

    /** Adds what is not there yet; returns how many were actually kept. */
    fun add(ctx: Context, incoming: List<ChatMessage>): Int = synchronized(lock) {
        ensureLoaded(ctx)
        val known = chats.mapTo(HashSet()) { it.id }
        val fresh = incoming.filter { it.id !in known }.distinctBy { it.id }
        if (fresh.isEmpty()) return 0
        chats = trim(chats + fresh)
        touchAndSave(ctx)
        val kept = chats.mapTo(HashSet()) { it.id }
        fresh.count { it.id in kept }
    }

    fun clear(ctx: Context) = synchronized(lock) {
        ensureLoaded(ctx)
        chats = emptyList()
        touchAndSave(ctx)
    }

    private fun trim(list: List<ChatMessage>): List<ChatMessage> =
        list.groupBy { it.source }
            .values.flatMap { perApp -> perApp.sortedByDescending { it.date }.take(KEEP) }
            .sortedByDescending { it.date }

    private fun touchAndSave(ctx: Context) {
        rev = System.currentTimeMillis()
        try {
            val o = JSONObject()
                .put("rev", rev)
                .put("chats", JSONArray(chats.map { it.toStoreJson() }))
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
            val a = JSONObject(f.readText(Charsets.UTF_8)).getJSONArray("chats")
            chats = trim((0 until a.length()).mapNotNull {
                try {
                    ChatMessage.fromStoreJson(a.getJSONObject(it))
                } catch (_: Exception) {
                    null
                }
            })
            rev = System.currentTimeMillis()
        } catch (e: Exception) {
            Log.w(TAG, "load failed (${e.javaClass.simpleName}) — starting empty")
            chats = emptyList()
        }
    }
}
