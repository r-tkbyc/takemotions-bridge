package com.takemotions.bridge.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Brings the remembered features back after a reboot or an app update, so a switch that
 * reads ON is actually serving.
 *
 * Only what [BridgeService] hosts comes back here. Captions and Camera cannot: Android
 * hands over playback sound one session at a time from a visible screen, and a camera
 * can only be used by a service started while the app is open.
 *
 * Some phones (Xiaomi / MIUI) block these broadcasts unless Autostart is allowed; opening
 * the app repairs it either way (MainActivity.onResume).
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val relevant = intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (!relevant) return
        // Starting a foreground service from these two broadcasts is exempt from the
        // background-start restrictions, and "specialUse" is not among the types
        // Android 15+ blocks at boot.
        BridgeService.sync(context)
    }
}
