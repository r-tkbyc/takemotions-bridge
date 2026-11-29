package com.takemotions.bridge.caption

import com.takemotions.bridge.core.LoopbackServer
import com.takemotions.bridge.core.Ports
import org.json.JSONObject

/**
 * Serves the live caption feed on http://127.0.0.1:8767 — moved over from Media Bridge
 * v2.0.0 with its wire contract unchanged (README: Endpoint contract). Polled by
 * NowPlaying (and caption-lab).
 *
 *   /caption
 *       -> {"app":"caption-bridge","running":bool,
 *           "status":"starting|ok|silent|stopped",
 *           "engine":..,"language":"en","translation":false,
 *           "silentForSec":n,"seq":n,"partial":"…",
 *           "lines":[{"id":n,"text":..,"ja":null,"t":ms}, …]}   // last 10, oldest first
 *   /health
 *       -> {"ok":true,"caption":true,"running":bool}
 *
 * Semantics for clients:
 *  - connection refused = captions are not running; treat exactly like status "stopped"
 *  - "seq" bumps on every content change; an unchanged seq means nothing new to render
 *  - "ja" is always null and "translation" always false, and "app" stays
 *    "caption-bridge": this app transcribes English only, translation belongs to the
 *    glasses app, and the values are frozen so existing clients keep parsing.
 *
 * The HTTP method is not checked. CORS headers are exactly Media Bridge's; response
 * compression is off (see [LoopbackServer]).
 */
class CaptionHttpServer : LoopbackServer(Ports.CAPTION) {

    override fun serve(session: IHTTPSession): Response {
        if (session.method == Method.OPTIONS) {
            return cors(newFixedLengthResponse(Response.Status.NO_CONTENT, "text/plain", ""))
        }
        return when (session.uri) {
            "/caption" -> {
                CaptureService.notePolled()
                cors(
                    newFixedLengthResponse(
                        Response.Status.OK, "application/json",
                        CaptureService.captionJson().toString()
                    )
                )
            }

            "/health" -> cors(
                newFixedLengthResponse(
                    Response.Status.OK, "application/json",
                    JSONObject()
                        .put("ok", true)
                        .put("caption", true)
                        .put("running", CaptureService.isRunning)
                        .toString()
                )
            )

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
