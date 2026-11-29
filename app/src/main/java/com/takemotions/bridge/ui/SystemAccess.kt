package com.takemotions.bridge.ui

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import com.takemotions.bridge.core.NotificationAccessService

/** Checks and shortcuts for the Android permissions shared by several tabs. */
object SystemAccess {

    /** "Notification access" — one grant for the whole app (Media and Message). */
    fun hasNotificationAccess(ctx: Context): Boolean {
        val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
            ?: return false
        val me = ctx.packageName
        return flat.split(":").any { ComponentName.unflattenFromString(it)?.packageName == me }
    }

    fun openNotificationAccessSettings(ctx: Context) {
        startOrSettings(ctx, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    /** True when Android will not throttle the app in the background to save battery. */
    fun isIgnoringBatteryOptimizations(ctx: Context): Boolean {
        val pm = ctx.getSystemService(PowerManager::class.java) ?: return false
        return pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }

    // A localhost bridge that must answer while the phone sleeps in a pocket is the
    // case this request exists for; it is sideloaded, not on Google Play.
    @SuppressLint("BatteryLife")
    fun requestIgnoreBatteryOptimizations(ctx: Context) {
        startOrSettings(
            ctx,
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:${ctx.packageName}")),
        )
    }

    /** App info: permissions, battery saver, and on Xiaomi phones Autostart. */
    fun openAppSettings(ctx: Context) {
        startOrSettings(
            ctx,
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.fromParts("package", ctx.packageName, null)),
        )
    }

    private var lastRebindAt = 0L

    /**
     * Gets the system to bind the notification listener again when access is granted but
     * the listener is not connected. requestRebind() alone does nothing on Xiaomi (it only
     * undoes requestUnbind), but switching the listener component off and on makes the
     * system notice it again and bind it. At most once every 30 seconds. (From Message
     * Bridge, where this fixed LINE / Discord going silent after every app update.)
     */
    fun rebindListenerIfDropped(ctx: Context) {
        if (!hasNotificationAccess(ctx) || NotificationAccessService.connected) return
        val now = System.currentTimeMillis()
        if (now - lastRebindAt < 30_000) return
        lastRebindAt = now
        val cn = ComponentName(ctx, NotificationAccessService::class.java)
        try {
            ctx.packageManager.setComponentEnabledSetting(
                cn, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP,
            )
            ctx.packageManager.setComponentEnabledSetting(
                cn, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP,
            )
        } catch (_: Exception) {
        }
        try {
            NotificationListenerService.requestRebind(cn)
        } catch (_: Exception) {
        }
    }

    fun isInstalled(ctx: Context, pkg: String): Boolean = try {
        ctx.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun startOrSettings(ctx: Context, intent: Intent) {
        try {
            ctx.startActivity(intent)
        } catch (_: Exception) {
            ctx.startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }
}
