package com.takemotions.bridge.camera

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.takemotions.bridge.core.BridgeNotification
import com.takemotions.bridge.core.CameraState
import com.takemotions.bridge.core.PortSlot
import com.takemotions.bridge.core.Ports
import com.takemotions.bridge.core.Prefs
import com.takemotions.bridge.core.ServeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Camera — moved over from Camera Bridge v1.0.0. A foreground service (camera type)
 * that serves :8768 and owns the [CameraEngine]. The camera itself is opened only when a
 * glasses app asks (/camera/open) and released on /camera/close; the service idles
 * otherwise.
 *
 * A watchdog also releases an HTTP-opened camera after [IDLE_CLOSE_MS] without a single
 * request, so a glasses app that disappears (exited from the ring, the phone locks, the
 * WebView dies) never leaves the camera running. SelfieFinder reopens it by itself: a
 * closed camera answers /preview with 503.
 *
 * Android only lets a service use the camera if it was started while the app was on
 * screen. So this is started from the Camera tab (and re-started when the app is
 * opened), never at boot, and it is not sticky. It shares the app's single
 * notification (same id) with the other services.
 *
 * It is a LifecycleOwner so CameraX can bind to it without an Activity.
 */
@RequiresApi(Build.VERSION_CODES.Q)
class CameraService : Service(), LifecycleOwner {

    companion object {
        const val ACTION_SYNC = "com.takemotions.bridge.CAMERA_SYNC"

        /** No HTTP request for this long → the camera is released (see the class doc). */
        const val IDLE_CLOSE_MS = 15_000L
        private const val IDLE_CHECK_MS = 3_000L

        /** How often the feature retries while another app holds :8768. */
        private const val RETRY_MS = 5_000L
        private const val TAG = "CameraService"

        /** Live handles for the Camera tab's readout and self test (null while stopped). */
        @Volatile var engine: CameraEngine? = null; private set
        @Volatile var server: CameraHttpServer? = null; private set

        /**
         * Make the service match the switch. Call only while the app is on screen —
         * that is what lets Android hand the camera to the service later.
         */
        fun sync(ctx: Context) {
            val i = Intent(ctx, CameraService::class.java).setAction(ACTION_SYNC)
            if (Prefs.cameraEnabled(ctx)) {
                ContextCompat.startForegroundService(ctx, i)
            } else if (CameraState.running) {
                ctx.startService(i)
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var watchdog: Job? = null
    private val handler = Handler(Looper.getMainLooper())
    private val retry = Runnable { reconcile() }
    private var slot: PortSlot? = null

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        BridgeNotification.ensureChannel(this)
        if (!startForegroundCompat()) {
            // Typically: started while the app was not on screen. It will come up the
            // next time the app is opened.
            shutdown()
            return START_NOT_STICKY
        }
        CameraState.running = true
        CameraState.error = null
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        reconcile()
        // Not sticky: a restart by the system would come from the background, where
        // Android refuses the camera. Opening the app brings it back instead.
        return START_NOT_STICKY
    }

    private fun reconcile() {
        handler.removeCallbacks(retry)
        if (!Prefs.cameraEnabled(this)) {
            shutdown()
            return
        }
        val eng = engine ?: CameraEngine(applicationContext, this).also { engine = it }
        val s = slot ?: PortSlot(Ports.CAMERA) { ctx -> CameraHttpServer(ctx, eng, Ports.CAMERA) }
            .also { slot = it }
        if (s.start(this)) {
            server = s.current as? CameraHttpServer
            startWatchdog()
        } else {
            handler.postDelayed(retry, RETRY_MS)
        }
        CameraState.serve = s.state
        if (s.state == ServeState.ERROR) CameraState.error = s.error
        BridgeNotification.refresh(this)
    }

    /** Releases an HTTP-opened camera nobody is using any more. */
    private fun startWatchdog() {
        if (watchdog?.isActive == true) return
        watchdog = scope.launch {
            while (isActive) {
                delay(IDLE_CHECK_MS)
                val eng = engine ?: continue
                if (eng.idleFor(IDLE_CLOSE_MS)) {
                    Log.i(TAG, "no request for $IDLE_CLOSE_MS ms → releasing the camera")
                    eng.close()
                }
            }
        }
    }

    private fun shutdown() {
        handler.removeCallbacks(retry)
        watchdog?.cancel()
        watchdog = null
        slot?.stop()
        slot = null
        server = null
        engine?.let { eng ->
            try {
                // On the main thread here: runBlocking { close() } would dead-lock
                // against Dispatchers.Main (the looper is what called us).
                eng.closeOnMain()
            } catch (e: Exception) {
                Log.w(TAG, "close on stop failed", e)
            }
            eng.release()
        }
        engine = null
        CameraState.running = false
        CameraState.serve = ServeState.OFF
        // Back to CREATED, not DESTROYED: a quick off → on can reach this same instance
        // before Android destroys it, and a destroyed lifecycle cannot come back.
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        // Shared notification id: Android keeps it while another service still uses it,
        // and the refresh redraws it without the Camera line.
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        BridgeNotification.refresh(this)
    }

    override fun onDestroy() {
        if (CameraState.running) shutdown()
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        scope.cancel()
        super.onDestroy()
    }

    private fun startForegroundCompat(): Boolean = try {
        startForeground(
            BridgeNotification.ID,
            BridgeNotification.build(this),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA,
        )
        true
    } catch (e: Exception) {
        Log.e(TAG, "startForeground (camera) refused", e)
        CameraState.error = e.message ?: e.javaClass.simpleName
        false
    }
}
