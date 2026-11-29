package com.takemotions.bridge.core

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.takemotions.bridge.media.MediaHttpServer
import com.takemotions.bridge.message.MailSync
import com.takemotions.bridge.message.MessageHttpServer
import com.takemotions.bridge.message.MessagePrefs

/**
 * The always-on foreground service ("specialUse"). It hosts the features that are
 * remembered settings and come back after a reboot — Media (:8766) and Message (:8769) —
 * and keeps them serving while the screen is off.
 *
 * It runs while at least one of its features is on, and stops itself when none is.
 * Every change goes through [sync], which reconciles the switches with the open ports.
 * A feature whose port is taken (the old single-feature bridge still running) rests and
 * tries again every few seconds; a resting Message also stops asking Gmail anything.
 */
class BridgeService : Service() {

    companion object {
        const val ACTION_SYNC = "com.takemotions.bridge.SYNC"
        private const val TAG = "BridgeService"

        /** How often a feature whose port is taken tries again. */
        private const val RETRY_MS = 5_000L

        /** Polled by the UI and the notification. */
        @Volatile
        var isRunning = false
            private set

        val media = PortSlot(Ports.MEDIA) { MediaHttpServer(it, Ports.MEDIA) }
        val message = PortSlot(Ports.MESSAGE) { MessageHttpServer(it, Ports.MESSAGE) }

        /** Make the running ports match the switches: start, update or stop the service. */
        fun sync(ctx: Context) {
            val i = Intent(ctx, BridgeService::class.java).setAction(ACTION_SYNC)
            if (Prefs.anyServiceFeatureEnabled(ctx)) {
                ContextCompat.startForegroundService(ctx, i)
            } else if (isRunning) {
                ctx.startService(i)
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val retry = Runnable { reconcile() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        MailSync.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Go foreground first, every time: a startForegroundService() has to be answered
        // within seconds even when the reconcile below finds nothing left to run.
        BridgeNotification.ensureChannel(this)
        startForegroundCompat()
        isRunning = true
        reconcile()
        return if (isRunning) START_STICKY else START_NOT_STICKY
    }

    private fun reconcile() {
        handler.removeCallbacks(retry)

        val wantMedia = Prefs.mediaEnabled(this)
        if (wantMedia) media.start(this) else media.stop()

        val wantMessage = Prefs.messageEnabled(this)
        if (wantMessage) startMessage() else stopMessage()

        if (!Prefs.anyServiceFeatureEnabled(this)) {
            shutdown()
            return
        }
        // A feature resting on a taken port tries again until the other app lets go.
        if ((wantMedia && !media.isServing) || (wantMessage && !message.isServing)) {
            handler.postDelayed(retry, RETRY_MS)
        }
        BridgeNotification.refresh(this)
    }

    /** Message on: open :8769, and run the Gmail checks while Gmail is switched on too. */
    private fun startMessage() {
        val wasServing = message.isServing
        message.start(this)
        if (!message.isServing) {
            MailSync.stopPeriodic()
            return
        }
        if (MessagePrefs.gmailEnabled(this)) {
            MailSync.startPeriodic()
            if (!wasServing) MailSync.requestCheck("bridge started")
        } else {
            MailSync.stopPeriodic()
        }
        // Just started (or the old Message Bridge just let go of the port): pick up the
        // LINE / Discord messages already waiting in the tray.
        if (!wasServing) NotificationAccessService.captureTray()
    }

    private fun stopMessage() {
        MailSync.stopPeriodic()
        message.stop()
    }

    private fun shutdown() {
        handler.removeCallbacks(retry)
        media.stop()
        stopMessage()
        isRunning = false
        // Shared notification id: if captions are still running Android keeps the
        // notification, and the refresh redraws it without the Media / Message lines.
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        BridgeNotification.refresh(this)
    }

    override fun onDestroy() {
        handler.removeCallbacks(retry)
        media.stop()
        stopMessage()
        isRunning = false
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val n = BridgeNotification.build(this)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    BridgeNotification.ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(BridgeNotification.ID, n)
            }
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed; retrying without a type", e)
            try {
                startForeground(BridgeNotification.ID, n)
            } catch (e2: Exception) {
                Log.e(TAG, "startForeground retry failed", e2)
            }
        }
    }
}
