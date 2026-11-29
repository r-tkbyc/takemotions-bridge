package com.takemotions.bridge.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.takemotions.bridge.R
import com.takemotions.bridge.camera.CameraEngine
import com.takemotions.bridge.camera.CameraService
import com.takemotions.bridge.core.CameraState
import com.takemotions.bridge.core.Ports
import com.takemotions.bridge.core.Prefs
import com.takemotions.bridge.core.ServeState
import kotlinx.coroutines.launch

/**
 * The Camera tab: switch → description → status → settings, then the self test (moved
 * over from Camera Bridge: see exactly what the glasses get, take a test photo).
 *
 * The switch is a remembered setting, but the service can only use the camera if it was
 * started while this screen is open — so it starts from here, and comes back whenever
 * the app is opened ([selfHeal]), never at boot. Construct in Activity.onCreate (it
 * registers an activity-result launcher), Android 10+ only.
 */
@RequiresApi(Build.VERSION_CODES.Q)
class CameraPanel(
    private val activity: AppCompatActivity,
    root: View,
    private val ensurePostNotifPermission: () -> Unit,
) {
    private val cameraSwitch: SwitchCompat = root.findViewById(R.id.cameraSwitch)
    private val serveText: TextView = root.findViewById(R.id.cameraServeText)
    private val permText: TextView = root.findViewById(R.id.cameraPermText)
    private val permBtn: Button = root.findViewById(R.id.cameraPermBtn)
    private val detailText: TextView = root.findViewById(R.id.cameraDetailText)
    private val testOpenBtn: Button = root.findViewById(R.id.cameraTestOpenBtn)
    private val testShotBtn: Button = root.findViewById(R.id.cameraTestShotBtn)
    private val previewImage: ImageView = root.findViewById(R.id.cameraPreviewImage)
    private val previewText: TextView = root.findViewById(R.id.cameraPreviewText)

    private var syncing = false
    private var shownSeq = -1L

    private val cameraPermLauncher =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                CameraService.sync(activity)
            } else {
                Prefs.setCameraEnabled(activity, false)
            }
            update()
        }

    init {
        cameraSwitch.setOnCheckedChangeListener { _, checked ->
            if (syncing) return@setOnCheckedChangeListener
            Prefs.setCameraEnabled(activity, checked)
            if (checked) {
                ensurePostNotifPermission()
                if (!hasCameraPermission()) {
                    cameraPermLauncher.launch(Manifest.permission.CAMERA)
                    return@setOnCheckedChangeListener
                }
            }
            CameraService.sync(activity)
            update()
        }
        permBtn.setOnClickListener { SystemAccess.openAppSettings(activity) }

        testOpenBtn.setOnClickListener {
            val eng = CameraService.engine ?: return@setOnClickListener
            activity.lifecycleScope.launch {
                if (eng.state == CameraEngine.State.OPEN) eng.close() else eng.open(null)
                update()
            }
        }
        testShotBtn.setOnClickListener {
            val eng = CameraService.engine ?: return@setOnClickListener
            testShotBtn.isEnabled = false
            activity.lifecycleScope.launch {
                val r = eng.capture()
                previewText.text =
                    if (r.ok) activity.getString(R.string.cam_saved, r.name ?: "")
                    else activity.getString(R.string.cam_capture_failed, r.error ?: "?")
                update()
            }
        }
    }

    /** Called when the app comes to the front: the only moment the camera service may start. */
    fun selfHeal() {
        if (Prefs.cameraEnabled(activity) && hasCameraPermission() && !CameraState.running) {
            CameraService.sync(activity)
        }
    }

    /** True while the self test (or a glasses app) has the camera open — refresh faster. */
    fun cameraOpen(): Boolean = CameraService.engine?.state == CameraEngine.State.OPEN

    fun update() {
        val enabled = Prefs.cameraEnabled(activity)
        syncing = true
        cameraSwitch.isChecked = enabled
        syncing = false

        val perm = hasCameraPermission()
        permText.text = activity.getString(
            if (perm) R.string.cam_perm_granted else R.string.cam_perm_missing
        )
        permBtn.visibility = if (perm) View.GONE else View.VISIBLE

        serveText.text = serveLine(enabled)

        val eng = CameraService.engine
        val srv = CameraService.server
        detailText.visibility = if (eng != null && CameraState.serve == ServeState.SERVING) View.VISIBLE else View.GONE
        if (eng != null) {
            detailText.text = buildString {
                append(activity.getString(R.string.cam_camera_state, stateLabel(eng.state)))
                eng.error?.let { append("  ($it)") }
                append('\n')
                val s = eng.settings
                append("preview  ${s.aspect} ${s.size} ${s.quality}\n")
                append("zoom     ${"%.2f".format(eng.zoom)}  [${"%.1f".format(eng.zoomMin)}–${"%.1f".format(eng.zoomMax)}]\n")
                append("ev       ${eng.ev}  [${eng.evMin}..${eng.evMax}] step ${"%.2f".format(eng.evStep)}\n")
                append("rotation ${eng.rotationLabel()}  frames ${eng.frameSeq}\n")
                append("photos   ${eng.photos}")
                eng.lastPhoto?.let { append("  last $it") }
                append('\n')
                append("requests ${srv?.requests ?: 0}  previews ${srv?.previews ?: 0}")
            }
        }

        val open = eng?.state == CameraEngine.State.OPEN
        testOpenBtn.isEnabled = eng != null && CameraState.serve == ServeState.SERVING
        testOpenBtn.text = activity.getString(if (open) R.string.cam_close else R.string.cam_open)
        testShotBtn.isEnabled = open && eng?.capturing == false

        val f = eng?.latestFrame
        if (open && f != null && f.seq != shownSeq) {
            shownSeq = f.seq
            val bmp = BitmapFactory.decodeByteArray(f.png, 0, f.png.size)
            if (bmp != null) previewImage.setImageBitmap(bmp)
            previewText.text = "#${f.seq}  ${f.width}x${f.height}  ${f.orientation}  ${f.png.size} B png"
        } else if (!open) {
            previewImage.setImageDrawable(null)
            shownSeq = -1
        }
    }

    private fun serveLine(enabled: Boolean): String {
        if (!enabled) return activity.getString(R.string.serve_off)
        if (!hasCameraPermission()) return activity.getString(R.string.cam_perm_missing)
        return when (CameraState.serve) {
            ServeState.SERVING -> activity.getString(R.string.serve_on, Ports.CAMERA)
            ServeState.PORT_BUSY ->
                if (SystemAccess.isInstalled(activity, Ports.OLD_CAMERA_PACKAGE)) {
                    activity.getString(R.string.serve_busy_old, Ports.CAMERA, Ports.OLD_CAMERA_NAME)
                } else {
                    activity.getString(R.string.serve_busy, Ports.CAMERA)
                }
            ServeState.ERROR -> activity.getString(R.string.serve_error, CameraState.error ?: "?")
            ServeState.OFF ->
                CameraState.error?.let { activity.getString(R.string.serve_error, it) }
                    ?: activity.getString(R.string.serve_starting)
        }
    }

    private fun stateLabel(s: CameraEngine.State): String = activity.getString(
        when (s) {
            CameraEngine.State.CLOSED -> R.string.cam_state_closed
            CameraEngine.State.OPENING -> R.string.cam_state_opening
            CameraEngine.State.OPEN -> R.string.cam_state_open
            CameraEngine.State.ERROR -> R.string.cam_state_error
        }
    )

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
}
