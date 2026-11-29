package com.takemotions.bridge.core

import android.content.Context
import android.util.Log
import java.net.BindException

/**
 * One feature's HTTP server on its fixed port, plus the live state the UI shows.
 *
 * If the port is already taken — typically by the old single-feature bridge still
 * running — the feature does not fight for it: it rests ([ServeState.PORT_BUSY]) and the
 * owning service retries until the port is free. Main thread only.
 */
class PortSlot(
    val port: Int,
    private val factory: (Context) -> LoopbackServer,
) {
    @Volatile
    var state: ServeState = ServeState.OFF
        private set

    /** Why the last start failed, for the UI. Null while serving or off. */
    @Volatile
    var error: String? = null
        private set

    private var server: LoopbackServer? = null

    val isServing: Boolean get() = server != null

    /** The server while serving, e.g. for a tab's request counters. */
    val current: LoopbackServer? get() = server

    /** Listen on [port] if not already. Returns true when serving. */
    fun start(ctx: Context): Boolean {
        if (server != null) return true
        val s = factory(ctx.applicationContext)
        return try {
            s.start()
            server = s
            state = ServeState.SERVING
            error = null
            true
        } catch (e: BindException) {
            safeStop(s)
            state = ServeState.PORT_BUSY
            error = e.message
            false
        } catch (e: Exception) {
            Log.e(TAG, "server on port $port failed to start", e)
            safeStop(s)
            state = ServeState.ERROR
            error = e.message ?: e.javaClass.simpleName
            false
        }
    }

    fun stop() {
        server?.let { safeStop(it) }
        server = null
        state = ServeState.OFF
        error = null
    }

    private fun safeStop(s: LoopbackServer) {
        try {
            s.stop()
        } catch (_: Exception) {
        }
    }

    private companion object {
        const val TAG = "PortSlot"
    }
}
