package com.takemotions.bridge.core

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.takemotions.bridge.MainActivity
import com.takemotions.bridge.R
import com.takemotions.bridge.caption.CaptureService

/**
 * The app's single ongoing notification. One app, one notification, whatever is
 * switched on: the text lists what is running and what is waiting for its port.
 *
 * Every foreground service of the app posts under the same [ID] (BridgeService for
 * Media and Message, CaptureService for captions, CameraService for Camera), so Android
 * shows one notification even when several run, and keeps it while any of them is still
 * in the foreground.
 */
object BridgeNotification {
    const val CHANNEL_ID = "bridge"
    const val ID = 1

    // PendingIntent request codes
    private const val RC_OPEN = 0
    private const val RC_STOP_CAPTIONS = 1

    fun ensureChannel(ctx: Context) {
        val mgr = ctx.getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(
            CHANNEL_ID, ctx.getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW
        )
        mgr.createNotificationChannel(ch)
    }

    fun build(ctx: Context): Notification {
        val running = mutableListOf<String>()
        val waiting = mutableListOf<String>()
        val mediaName = ctx.getString(R.string.tab_media)
        when (BridgeService.media.state) {
            ServeState.SERVING -> running += mediaName
            ServeState.PORT_BUSY, ServeState.ERROR ->
                waiting += ctx.getString(R.string.notif_waiting, mediaName, Ports.MEDIA)
            ServeState.OFF -> {}
        }
        if (CaptureService.isRunning) running += ctx.getString(R.string.feature_captions)
        val messageName = ctx.getString(R.string.tab_message)
        when (BridgeService.message.state) {
            ServeState.SERVING -> running += messageName
            ServeState.PORT_BUSY, ServeState.ERROR ->
                waiting += ctx.getString(R.string.notif_waiting, messageName, Ports.MESSAGE)
            ServeState.OFF -> {}
        }
        val cameraName = ctx.getString(R.string.tab_camera)
        when {
            CameraState.serve == ServeState.SERVING -> running += cameraName
            CameraState.serve == ServeState.PORT_BUSY ->
                waiting += ctx.getString(R.string.notif_waiting, cameraName, Ports.CAMERA)
            // Switched on, but not running since a restart: Android only hands the camera
            // to a service started while the app is open.
            Prefs.cameraEnabled(ctx) && !CameraState.running ->
                waiting += ctx.getString(R.string.notif_camera_open_app, cameraName)
        }

        val lines = buildList {
            if (running.isNotEmpty()) add(ctx.getString(R.string.notif_running, running.joinToString(" · ")))
            addAll(waiting)
        }
        val open = PendingIntent.getActivity(
            ctx, RC_OPEN,
            Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setContentTitle(ctx.getString(R.string.app_name))
            .setContentText(lines.joinToString("  ").ifEmpty { ctx.getString(R.string.notif_idle) })
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setSmallIcon(R.drawable.ic_stat_logo)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
        // Captions are the one thing worth stopping straight from the shade: they hold
        // the playback capture (and Android hides notification text meanwhile).
        if (CaptureService.isRunning) {
            val stopCaptions = PendingIntent.getService(
                ctx, RC_STOP_CAPTIONS,
                Intent(ctx, CaptureService::class.java).setAction(CaptureService.ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(0, ctx.getString(R.string.notif_stop_captions), stopCaptions)
        }
        return builder.build()
    }

    /** Redraw the notification after a feature changed state (if any service shows it). */
    fun refresh(ctx: Context) {
        if (!BridgeService.isRunning && !CaptureService.isRunning && !CameraState.running) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return
        ctx.getSystemService(NotificationManager::class.java)?.notify(ID, build(ctx))
    }
}
