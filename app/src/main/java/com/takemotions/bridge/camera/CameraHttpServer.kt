package com.takemotions.bridge.camera

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.takemotions.bridge.core.LoopbackServer
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.ByteArrayInputStream

/**
 * Serves the rear camera to the SelfieFinder glasses app on http://127.0.0.1:8768 — moved
 * over from Camera Bridge v1.0.0 with its wire contract unchanged (README: Endpoint
 * contract). The HTTP method is not checked; CORS headers are exactly Camera Bridge's;
 * response compression is off (see [LoopbackServer]).
 *
 *
 *   GET /health                 -> {"ok":true,"app":"camera-bridge","version":..,"camera":"closed|opening|open|error"}
 *   GET /state                  -> full state: camera, settings, zoom/ev + ranges, rotation, frameSeq, photos
 *   GET /camera/open?aspect=4:3&size=large&quality=soft6&zoom=1.0&ev=0
 *                               -> opens the rear camera with those settings (all optional)
 *   GET /camera/close           -> releases the camera (the service keeps running)
 *                                  A camera opened over HTTP is also released on its own
 *                                  once no request has arrived for CameraService.IDLE_CLOSE_MS
 *                                  (the glasses app can be closed without saying goodbye).
 *   GET /camera/set?...         -> same parameters as open, applied live (aspect rebinds)
 *   GET /preview?since=N&wait=M -> image/png (8-bit grey) of the newest frame; waits up to
 *                                  M ms (default 600) for a frame newer than N; 204 if none
 *                                  arrived, 503 if the camera is not open.
 *                                  Headers: X-Seq, X-Width, X-Height, X-Orientation
 *   GET /capture                -> takes the photo, saves it to DCIM/SelfieFinder, plays the
 *                                  shutter sound; answers when the file is written
 *                                  {"ok":bool,"name":..,"uri":..,"photos":n,"error":..}
 *
 * Bound to the loopback interface only — never reachable off-device. CORS "*" and
 * Cache-Control: no-store on every response so the Even WebView companion can fetch it.
 */
@RequiresApi(Build.VERSION_CODES.Q)
class CameraHttpServer(
    private val appContext: Context,
    private val engine: CameraEngine,
    port: Int,
) : LoopbackServer(port) {

    companion object {
        private const val DEFAULT_WAIT_MS = 600L
        private const val MAX_WAIT_MS = 3000L
    }

    @Volatile var requests = 0L; private set
    @Volatile var previews = 0L; private set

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
        engine.markUse() // feeds the idle auto-close watchdog
        val uri = session.uri
        val q = session.parameters.mapValues { it.value.firstOrNull() ?: "" }
        return try {
            when (uri) {
                "/health" -> json(
                    JSONObject()
                        .put("ok", true)
                        .put("app", "camera-bridge")
                        .put("version", versionName)
                        .put("camera", engine.state.name.lowercase())
                )
                "/state" -> json(stateJson())
                "/camera/open" -> {
                    val s = engine.settings
                    val initial = s.copy(
                        aspect = q["aspect"]?.takeIf { it in PreviewSettings.ASPECTS } ?: s.aspect,
                        size = q["size"]?.takeIf { it in PreviewSettings.SIZES } ?: s.size,
                        quality = q["quality"]?.takeIf { it in PreviewSettings.QUALITIES } ?: s.quality,
                    )
                    val ok = runBlocking { engine.open(initial, autoClose = true) }
                    if (ok && (q["zoom"] != null || q["ev"] != null)) {
                        runBlocking { engine.apply(null, null, null, q["zoom"]?.toFloatOrNull(), q["ev"]?.toIntOrNull()) }
                    }
                    json(stateJson().put("ok", ok))
                }
                "/camera/close" -> {
                    runBlocking { engine.close() }
                    json(stateJson().put("ok", true))
                }
                "/camera/set" -> {
                    runBlocking {
                        engine.apply(q["aspect"], q["size"], q["quality"], q["zoom"]?.toFloatOrNull(), q["ev"]?.toIntOrNull())
                    }
                    json(stateJson().put("ok", true))
                }
                "/preview" -> preview(q)
                "/capture" -> {
                    val r = runBlocking { engine.capture() }
                    json(
                        JSONObject()
                            .put("ok", r.ok)
                            .put("name", r.name ?: JSONObject.NULL)
                            .put("uri", r.uri ?: JSONObject.NULL)
                            .put("photos", engine.photos)
                            .put("error", r.error ?: JSONObject.NULL)
                    )
                }
                else -> cors(
                    newFixedLengthResponse(Response.Status.NOT_FOUND, "application/json", "{\"error\":\"not found\"}")
                )
            }
        } catch (e: Exception) {
            cors(
                newFixedLengthResponse(
                    Response.Status.INTERNAL_ERROR, "application/json",
                    JSONObject().put("ok", false).put("error", e.message ?: e.javaClass.simpleName).toString(),
                )
            )
        }
    }

    private fun preview(q: Map<String, String>): Response {
        if (engine.state != CameraEngine.State.OPEN) {
            return cors(
                newFixedLengthResponse(
                    Response.Status.SERVICE_UNAVAILABLE, "application/json",
                    JSONObject().put("ok", false).put("camera", engine.state.name.lowercase()).toString(),
                )
            )
        }
        val since = q["since"]?.toLongOrNull() ?: 0L
        val wait = (q["wait"]?.toLongOrNull() ?: DEFAULT_WAIT_MS).coerceIn(0L, MAX_WAIT_MS)
        val f = engine.awaitFrame(since, wait)
            ?: return cors(newFixedLengthResponse(Response.Status.NO_CONTENT, "text/plain", ""))
        previews++
        val r = newFixedLengthResponse(
            Response.Status.OK, "image/png", ByteArrayInputStream(f.png), f.png.size.toLong(),
        )
        r.addHeader("X-Seq", f.seq.toString())
        r.addHeader("X-Width", f.width.toString())
        r.addHeader("X-Height", f.height.toString())
        r.addHeader("X-Orientation", f.orientation)
        r.addHeader("Access-Control-Expose-Headers", "X-Seq, X-Width, X-Height, X-Orientation")
        return cors(r)
    }

    private fun stateJson(): JSONObject {
        val s = engine.settings
        val f = engine.latestFrame
        return JSONObject()
            .put("camera", engine.state.name.lowercase())
            .put("error", engine.error ?: JSONObject.NULL)
            .put("aspect", s.aspect)
            .put("size", s.size)
            .put("quality", s.quality)
            .put("zoom", engine.zoom.toDouble())
            .put("zoomMin", engine.zoomMin.toDouble())
            .put("zoomMax", engine.zoomMax.toDouble())
            .put("ev", engine.ev)
            .put("evMin", engine.evMin)
            .put("evMax", engine.evMax)
            .put("evStep", engine.evStep.toDouble())
            .put("rotation", engine.rotationLabel())
            .put("frameSeq", engine.frameSeq)
            .put("width", f?.width ?: 0)
            .put("height", f?.height ?: 0)
            .put("orientation", f?.orientation ?: JSONObject.NULL)
            .put("photos", engine.photos)
            .put("lastPhoto", engine.lastPhoto ?: JSONObject.NULL)
            .put("capturing", engine.capturing)
            .put("version", versionName)
    }

    private fun json(o: JSONObject): Response =
        cors(newFixedLengthResponse(Response.Status.OK, "application/json", o.toString()))

    private fun cors(r: Response): Response {
        r.addHeader("Access-Control-Allow-Origin", "*")
        r.addHeader("Access-Control-Allow-Methods", "GET, OPTIONS")
        r.addHeader("Access-Control-Allow-Headers", "*")
        r.addHeader("Cache-Control", "no-store")
        return r
    }
}
