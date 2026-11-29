package com.takemotions.bridge.media

import android.content.Context
import com.takemotions.bridge.caption.CaptureService
import com.takemotions.bridge.core.LoopbackServer
import com.takemotions.bridge.core.Prefs
import org.json.JSONObject

/**
 * Serves the currently-playing media on http://127.0.0.1:8766 — moved over from Media
 * Bridge v2.0.0 with its wire contract unchanged (README: Endpoint contract):
 *
 *   /media
 *       -> {"playing":bool,"state":"playing|paused|stopped|buffering|unknown|none",
 *           "package":..,"app":..,"title":..,"artist":..,"album":..,
 *           "position":ms,"duration":ms,"live":bool,
 *           "canSeek":bool,"volume":n,"volumeMax":n,"enabled":true}
 *       (or {"enabled":false} in the moment between the switch going off and the port
 *       closing)
 *   /media/<action>   action = play|pause|playpause|next|prev|volup|voldown|seek
 *       -> {"ok":bool,"action":..}  — seek takes ?pos=<ms> or ?by=<ms> and adds "position"
 *   /health
 *       -> {"ok":true,"media":bool,"caption":bool,"captionRunning":bool,"version":".."}
 *
 * The HTTP method is deliberately not checked: NowPlaying sends its commands as POST.
 * CORS headers are exactly Media Bridge's. Response compression is off (see
 * [LoopbackServer]); the decoded bodies are the same.
 */
class MediaHttpServer(private val appContext: Context, port: Int) : LoopbackServer(port) {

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

        val uri = session.uri
        return when {
            // Now-playing media (read). /media
            uri == "/media" -> {
                val body = if (!Prefs.mediaEnabled(appContext)) {
                    JSONObject().put("enabled", false).toString()
                } else {
                    MediaHub.currentJson(appContext).put("enabled", true).toString()
                }
                cors(newFixedLengthResponse(Response.Status.OK, "application/json", body))
            }

            // Media control. /media/<action> = play|pause|playpause|next|prev|volup|voldown|seek
            uri.startsWith("/media/") -> {
                val body = if (!Prefs.mediaEnabled(appContext)) {
                    "{\"ok\":false,\"error\":\"media disabled\"}"
                } else {
                    val action = uri.substringAfterLast('/')
                    // Query string, first value per name — only seek reads it (pos / by).
                    val params = session.parameters.mapValues { it.value.firstOrNull() ?: "" }
                    val res = MediaHub.command(appContext, action, params)
                    JSONObject().put("ok", res.ok).put("action", action)
                        .apply { if (res.position >= 0L) put("position", res.position) }
                        .toString()
                }
                cors(newFixedLengthResponse(Response.Status.OK, "application/json", body))
            }

            uri == "/health" -> {
                val body = JSONObject()
                    .put("ok", true)
                    .put("media", Prefs.mediaEnabled(appContext))
                    // Capability probe (added in Media Bridge v2, never changed): whether
                    // this phone can do captions at all, and whether they run right now.
                    // Without it an idle bridge looks like Media Bridge v1, because :8767
                    // only exists while capturing.
                    .put("caption", CaptureService.isSupported())
                    .put("captionRunning", CaptureService.isRunning)
                    // Which build a user is on, for support.
                    .put("version", versionName)
                    .toString()
                cors(newFixedLengthResponse(Response.Status.OK, "application/json", body))
            }

            else -> cors(
                newFixedLengthResponse(
                    Response.Status.NOT_FOUND, "application/json", "{\"error\":\"not found\"}"
                )
            )
        }
    }

    private fun cors(r: Response): Response {
        r.addHeader("Access-Control-Allow-Origin", "*")
        r.addHeader("Access-Control-Allow-Methods", "GET, OPTIONS")
        r.addHeader("Access-Control-Allow-Headers", "*")
        r.addHeader("Cache-Control", "no-store")
        return r
    }
}
