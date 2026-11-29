package com.takemotions.bridge.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import com.takemotions.bridge.R
import com.takemotions.bridge.caption.CaptureService
import com.takemotions.bridge.core.PortCheck
import com.takemotions.bridge.core.Ports

/**
 * The captions card on the Media tab — independent of the Media switch, as in Media
 * Bridge. Construct it in Activity.onCreate (it registers activity-result launchers).
 *
 * The switch means "running now", not a remembered setting: Android grants playback
 * capture one session at a time, from a visible screen, so turning it on always asks,
 * and a restart (or the notification's stop button) turns it off. Same shape as the
 * system VPN toggle, and for the same reason.
 */
class CaptionsPanel(
    private val activity: AppCompatActivity,
    root: View,
    private val ensurePostNotifPermission: () -> Unit,
) {
    private val card: View = root.findViewById(R.id.captionCard)
    private val unsupported: View = root.findViewById(R.id.captionUnsupported)
    private val switch: SwitchCompat = root.findViewById(R.id.captionSwitch)
    private val statusText: TextView = root.findViewById(R.id.captionStatusText)
    private val previewText: TextView = root.findViewById(R.id.captionPreviewText)

    private var syncing = false

    /**
     * When the switch was flipped on, while the permission dialogs are up and the
     * service is starting. In that gap the switch is on but nothing runs yet, and the
     * UI must not read it as "stopped" and flip it back. 0 = not pending; it times out
     * so a failed start cannot strand the switch on.
     */
    private var pendingSince = 0L

    /** Why the last attempt did not start, shown instead of "Off" until the next try. */
    private var notice: String? = null

    // Captions need RECORD_AUDIO before the projection consent — Android routes the
    // captured playback mix through AudioRecord, so it insists on the mic permission
    // even though no microphone is ever opened.
    private val audioPermLauncher =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                launchProjectionConsent()
            } else {
                failed(activity.getString(R.string.cap_perm_denied))
            }
        }

    private val projectionLauncher =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val data = res.data
            if (res.resultCode == Activity.RESULT_OK && data != null) {
                startCaptureService(res.resultCode, data)
            } else {
                failed(activity.getString(R.string.cap_declined))
            }
        }

    val isSupported = CaptureService.isSupported()

    init {
        card.visibility = if (isSupported) View.VISIBLE else View.GONE
        unsupported.visibility = if (isSupported) View.GONE else View.VISIBLE

        switch.setOnCheckedChangeListener { _, checked ->
            if (syncing) return@setOnCheckedChangeListener
            if (checked) {
                if (!CaptureService.isRunning) start()
            } else {
                pendingSince = 0L
                if (CaptureService.isRunning) {
                    activity.startService(
                        Intent(activity, CaptureService::class.java).setAction(CaptureService.ACTION_STOP)
                    )
                }
            }
        }
    }

    private fun start() {
        // The consent is one-shot: do not spend it on a port the old Media Bridge still
        // holds with its captions on — say so and leave the switch off instead.
        if (!PortCheck.isFree(Ports.CAPTION)) {
            failed(busyMessage())
            return
        }
        notice = null
        pendingSince = SystemClock.elapsedRealtime()
        statusText.text = activity.getString(R.string.cap_waiting)
        ensurePostNotifPermission()
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            launchProjectionConsent()
        } else {
            audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun launchProjectionConsent() {
        val mgr = activity.getSystemService(MediaProjectionManager::class.java)
        // Android 14+ consent otherwise defaults to single-app sharing, which adds a
        // "next → pick the app" step. Only the audio mix is taken (no video), so ask
        // for whole-display capture up front: the dialog becomes a single Start tap.
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mgr.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mgr.createScreenCaptureIntent()
        }
        projectionLauncher.launch(intent)
    }

    private fun startCaptureService(resultCode: Int, data: Intent) {
        val i = Intent(activity, CaptureService::class.java)
            .setAction(CaptureService.ACTION_START)
            .putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
            .putExtra(CaptureService.EXTRA_RESULT_DATA, data)
        ContextCompat.startForegroundService(activity, i)
    }

    /** Nothing started: put the switch back down and say why. */
    private fun failed(message: String) {
        notice = message
        setSwitch(false)
        statusText.text = message
        previewText.visibility = View.GONE
    }

    /** Move the switch without the listener treating it as a tap. */
    private fun setSwitch(checked: Boolean) {
        syncing = true
        switch.isChecked = checked
        syncing = false
        if (!checked) pendingSince = 0L
    }

    private fun awaitingConsent(): Boolean =
        pendingSince != 0L && SystemClock.elapsedRealtime() - pendingSince < PENDING_MS

    private fun busyMessage(): String =
        if (SystemAccess.isInstalled(activity, Ports.OLD_MEDIA_PACKAGE)) {
            activity.getString(R.string.cap_busy_old, Ports.CAPTION, Ports.OLD_MEDIA_NAME)
        } else {
            activity.getString(R.string.cap_busy, Ports.CAPTION)
        }

    fun update() {
        if (!isSupported) return
        val running = CaptureService.isRunning
        if (running) {
            pendingSince = 0L
            notice = null
        }

        // The service is the truth: it also stops from the notification, and it never
        // comes back on its own, so the switch follows it — except during the start-up
        // gap, where the launcher callbacks own the switch instead.
        if (switch.isChecked != running && (running || !awaitingConsent())) {
            setSwitch(running)
        }

        if (!running) {
            if (!awaitingConsent()) {
                statusText.text = when {
                    CaptureService.portBusy -> busyMessage()
                    notice != null -> notice
                    else -> activity.getString(R.string.cap_off)
                }
            }
            previewText.visibility = View.GONE
            return
        }

        val now = System.currentTimeMillis()
        val elapsed = (now - CaptureService.startedAtMs) / 1000
        val silentFor =
            if (CaptureService.lastLoudMs == 0L) elapsed
            else (now - CaptureService.lastLoudMs) / 1000

        statusText.text = buildString {
            append(
                activity.getString(
                    R.string.cap_running,
                    (elapsed / 60).toInt(), (elapsed % 60).toInt(),
                    CaptureService.finalCount.get(), CaptureService.levelDb.toInt(),
                )
            )
            append("\n")
            val poll = CaptureService.lastPollMs
            append(
                if (poll == 0L) activity.getString(R.string.cap_serving_waiting, Ports.CAPTION)
                else activity.getString(R.string.cap_serving_read, Ports.CAPTION, ((now - poll) / 1000).toInt())
            )
            if (silentFor >= 8) {
                append("\n")
                append(activity.getString(R.string.cap_silent, silentFor.toInt()))
            }
        }

        val lines = CaptureService.transcriptSnapshot().lines().takeLast(4)
        val partial = CaptureService.partialText
        previewText.text = when {
            lines.any { it.isNotBlank() } ->
                lines.joinToString("\n") + if (partial.isNotBlank()) "\n$partial…" else ""
            partial.isNotBlank() -> "$partial…"
            else -> activity.getString(R.string.cap_listening)
        }
        previewText.visibility = View.VISIBLE
    }

    private companion object {
        /** How long the switch may stay on waiting for consent + service start. */
        const val PENDING_MS = 8_000L
    }
}
