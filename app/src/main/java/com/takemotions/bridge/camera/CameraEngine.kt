package com.takemotions.bridge.camera

import android.content.ContentValues
import android.content.Context
import android.media.MediaActionSound
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.util.Rational
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import androidx.annotation.RequiresApi
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Owns the rear camera through CameraX. Two use cases share one ViewPort, so the preview
 * the glasses see is exactly the region the photo will contain:
 *
 *   ImageAnalysis → [FramePipeline] → latest [Frame]  (served by /preview)
 *   ImageCapture  → JPEG into DCIM/SelfieFinder      (triggered by /capture)
 *
 * Everything that touches CameraX runs on the main thread (its contract); the HTTP
 * threads hop over with `withContext(Dispatchers.Main)`.
 */
// Android 10+: photos go to DCIM/SelfieFinder through MediaStore's RELATIVE_PATH, which
// needs no storage permission. The Camera tab is hidden below this.
@RequiresApi(Build.VERSION_CODES.Q)
class CameraEngine(private val context: Context, private val lifecycleOwner: LifecycleOwner) {

    enum class State { CLOSED, OPENING, OPEN, ERROR }

    companion object {
        private const val TAG = "CameraEngine"
        private const val ANALYSIS_MIN_INTERVAL_MS = 100L // ≤10 fps through the pipeline
        private const val CAPTURE_TIMEOUT_MS = 8000L
        const val ALBUM = "SelfieFinder"
    }

    @Volatile var state = State.CLOSED; private set
    @Volatile var error: String? = null; private set
    @Volatile var settings = PreviewSettings(); private set

    @Volatile var zoom = 1f; private set
    @Volatile var zoomMin = 1f; private set
    @Volatile var zoomMax = 1f; private set
    @Volatile var ev = 0; private set
    @Volatile var evMin = 0; private set
    @Volatile var evMax = 0; private set
    @Volatile var evStep = 0f; private set

    @Volatile var deviceRotation = Surface.ROTATION_0; private set
    @Volatile var photos = 0; private set
    @Volatile var lastPhoto: String? = null; private set
    @Volatile var capturing = false; private set

    /**
     * Idle auto-close: when the camera was opened over HTTP (a glasses app), it is
     * released again once nobody has called for [IDLE_CLOSE_MS]. Without it the camera
     * would stay open forever whenever the glasses app goes away without a /camera/close
     * — which is exactly what happens when the user exits it from the ring. A camera
     * opened from the Self test UI keeps running (the user is watching it).
     */
    @Volatile var autoClose = false; private set
    @Volatile var lastUseAtMs = 0L; private set

    fun markUse() {
        lastUseAtMs = SystemClock.elapsedRealtime()
    }

    /** True when the camera has been open and unused long enough to release it. */
    fun idleFor(ms: Long): Boolean =
        state == State.OPEN && autoClose && SystemClock.elapsedRealtime() - lastUseAtMs > ms

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var analysis: ImageAnalysis? = null
    private var capture: ImageCapture? = null
    private var boundPortrait: Boolean? = null
    private var boundAspect: String? = null
    private var orientationListener: OrientationEventListener? = null
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val shutter = MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) }

    // Latest processed frame + waiters (HTTP long-poll).
    private val frameLock = Object()
    @Volatile private var latest: Frame? = null
    private var seq = 0L
    private var lastProcessedAt = 0L

    val frameSeq: Long get() = latest?.seq ?: 0L
    val latestFrame: Frame? get() = latest

    // ── open / close ──

    suspend fun open(initial: PreviewSettings?, autoClose: Boolean = false): Boolean = withContext(Dispatchers.Main) {
        if (initial != null) settings = initial
        this@CameraEngine.autoClose = autoClose
        markUse()
        if (state == State.OPEN) {
            // Already open: just honour a changed aspect (needs a rebind).
            if (boundAspect != settings.aspect) bind()
            return@withContext true
        }
        state = State.OPENING
        error = null
        try {
            val p = provider ?: awaitProvider().also { provider = it }
            startOrientationListener()
            bind()
            state = State.OPEN
            Log.i(TAG, "camera open: ${settings}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "camera open failed", e)
            error = e.message ?: e.javaClass.simpleName
            state = State.ERROR
            false
        }
    }

    suspend fun close() = withContext(Dispatchers.Main) { closeOnMain() }

    /** Same as [close] for callers that are already on the main thread (the service). */
    fun closeOnMain() {
        try {
            provider?.unbindAll()
        } catch (e: Exception) {
            Log.w(TAG, "unbindAll failed", e)
        }
        orientationListener?.disable()
        orientationListener = null
        camera = null
        analysis = null
        capture = null
        boundPortrait = null
        boundAspect = null
        synchronized(frameLock) {
            latest = null
            frameLock.notifyAll()
        }
        state = State.CLOSED
        autoClose = false
        // A session's zoom / exposure does not outlive the camera: closing the app (or
        // the idle auto-close) hands the next one a plain 1.0x / EV 0 (user decision,
        // 2026-09-22). Aspect / size / quality are companion settings and do persist.
        zoom = 1f
        ev = 0
        Log.i(TAG, "camera closed")
    }

    private suspend fun awaitProvider(): ProcessCameraProvider {
        val d = CompletableDeferred<ProcessCameraProvider>()
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                d.complete(future.get())
            } catch (e: Exception) {
                d.completeExceptionally(e)
            }
        }, ContextCompat.getMainExecutor(context))
        return d.await()
    }

    /** Portrait/landscape class of the current device rotation. */
    private fun isPortrait(rotation: Int) = rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180

    /** (Re)bind both use cases with a ViewPort that matches the photo aspect, upright. */
    private fun bind() {
        val p = provider ?: return
        val rotation = deviceRotation
        val portrait = isPortrait(rotation)
        val (rw, rh) = settings.ratio()
        val ratio = if (portrait) Rational(rh, rw) else Rational(rw, rh)

        val analysisUc = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                    )
                    .build()
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .setTargetRotation(rotation)
            .build()
        analysisUc.setAnalyzer(analysisExecutor) { image ->
            try {
                val now = System.currentTimeMillis()
                if (now - lastProcessedAt >= ANALYSIS_MIN_INTERVAL_MS) {
                    lastProcessedAt = now
                    val f = FramePipeline.process(image, settings, ++seq)
                    synchronized(frameLock) {
                        latest = f
                        frameLock.notifyAll()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "frame pipeline failed", e)
            } finally {
                image.close()
            }
        }

        val captureUc = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                    .build()
            )
            .setTargetRotation(rotation)
            .build()

        val viewPort = ViewPort.Builder(ratio, rotation).build()
        val group = UseCaseGroup.Builder()
            .setViewPort(viewPort)
            .addUseCase(analysisUc)
            .addUseCase(captureUc)
            .build()

        p.unbindAll()
        val cam = p.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, group)
        camera = cam
        analysis = analysisUc
        capture = captureUc
        boundPortrait = portrait
        boundAspect = settings.aspect

        // Ranges from this camera; re-apply the user's zoom / EV (a rebind resets them).
        val zs = cam.cameraInfo.zoomState.value
        if (zs != null) {
            zoomMin = zs.minZoomRatio
            zoomMax = zs.maxZoomRatio
        }
        val es = cam.cameraInfo.exposureState
        if (es.isExposureCompensationSupported) {
            evMin = es.exposureCompensationRange.lower
            evMax = es.exposureCompensationRange.upper
            evStep = es.exposureCompensationStep.toFloat()
        } else {
            evMin = 0; evMax = 0; evStep = 0f
        }
        applyZoomAndEv()
        Log.i(TAG, "bound: rotation=$rotation portrait=$portrait ratio=$ratio zoom=[$zoomMin..$zoomMax] ev=[$evMin..$evMax]")
    }

    private fun applyZoomAndEv() {
        val cam = camera ?: return
        zoom = zoom.coerceIn(zoomMin, zoomMax)
        cam.cameraControl.setZoomRatio(zoom)
        if (evStep > 0f) {
            ev = ev.coerceIn(evMin, evMax)
            cam.cameraControl.setExposureCompensationIndex(ev)
        }
    }

    private fun startOrientationListener() {
        if (orientationListener != null) return
        val l = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val rot = when (orientation) {
                    in 45..134 -> Surface.ROTATION_270
                    in 135..224 -> Surface.ROTATION_180
                    in 225..314 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                if (rot == deviceRotation) return
                deviceRotation = rot
                // Same portrait/landscape class → only the target rotation moves (cheap).
                // Class flipped → the ViewPort aspect must flip too → rebind.
                if (state == State.OPEN) {
                    if (boundPortrait == isPortrait(rot)) {
                        analysis?.targetRotation = rot
                        capture?.targetRotation = rot
                    } else {
                        try {
                            bind()
                        } catch (e: Exception) {
                            Log.e(TAG, "rebind on rotation failed", e)
                        }
                    }
                }
            }
        }
        l.enable()
        orientationListener = l
    }

    // ── runtime settings ──

    /** Apply partial changes. Aspect changes rebind; size/quality only affect the pipeline. */
    suspend fun apply(
        aspect: String?, size: String?, quality: String?, zoom: Float?, ev: Int?,
    ) = withContext(Dispatchers.Main) {
        var s = settings
        if (aspect != null && aspect in PreviewSettings.ASPECTS) s = s.copy(aspect = aspect)
        if (size != null && size in PreviewSettings.SIZES) s = s.copy(size = size)
        if (quality != null && quality in PreviewSettings.QUALITIES) s = s.copy(quality = quality)
        val aspectChanged = s.aspect != settings.aspect
        settings = s
        if (zoom != null) this@CameraEngine.zoom = zoom
        if (ev != null) this@CameraEngine.ev = ev
        if (state == State.OPEN) {
            if (aspectChanged) {
                try {
                    bind()
                } catch (e: Exception) {
                    Log.e(TAG, "rebind on aspect failed", e)
                    error = e.message
                }
            } else {
                applyZoomAndEv()
            }
        }
    }

    // ── frames ──

    /** Latest frame newer than `since`, waiting up to `timeoutMs` for one. */
    fun awaitFrame(since: Long, timeoutMs: Long): Frame? {
        val deadline = System.currentTimeMillis() + timeoutMs
        synchronized(frameLock) {
            while (true) {
                val f = latest
                if (f != null && f.seq > since) return f
                val remain = deadline - System.currentTimeMillis()
                if (remain <= 0) return null
                try {
                    frameLock.wait(remain)
                } catch (_: InterruptedException) {
                    return null
                }
            }
        }
    }

    // ── capture ──

    class CaptureResult(val ok: Boolean, val name: String?, val uri: String?, val error: String?)

    suspend fun capture(): CaptureResult {
        val uc = withContext(Dispatchers.Main) { capture }
            ?: return CaptureResult(false, null, null, "camera not open")
        if (capturing) return CaptureResult(false, null, null, "busy")
        capturing = true
        try {
            val name = "SF_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/$ALBUM")
            }
            val options = ImageCapture.OutputFileOptions.Builder(
                context.contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values,
            ).build()
            val done = CompletableDeferred<CaptureResult>()
            shutter.play(MediaActionSound.SHUTTER_CLICK)
            uc.takePicture(options, ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    photos++
                    lastPhoto = name
                    done.complete(CaptureResult(true, name, output.savedUri?.toString(), null))
                }

                override fun onError(exception: ImageCaptureException) {
                    Log.e(TAG, "capture failed", exception)
                    done.complete(CaptureResult(false, null, null, exception.message ?: "capture error"))
                }
            })
            return withTimeoutOrNull(CAPTURE_TIMEOUT_MS) { done.await() }
                ?: CaptureResult(false, null, null, "capture timeout")
        } finally {
            capturing = false
        }
    }

    fun rotationLabel(): String = when (deviceRotation) {
        Surface.ROTATION_90 -> "90"
        Surface.ROTATION_180 -> "180"
        Surface.ROTATION_270 -> "270"
        else -> "0"
    }

    fun release() {
        analysisExecutor.shutdown()
        shutter.release()
    }
}
