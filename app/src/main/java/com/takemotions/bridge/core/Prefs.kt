package com.takemotions.bridge.core

import android.content.Context

/**
 * User-changeable settings, persisted in SharedPreferences. One switch per feature —
 * a feature that is off opens no port and asks for no permission.
 */
object Prefs {
    private const val NAME = "bridge_prefs"
    private const val KEY_MEDIA_ENABLED = "media_enabled"
    private const val KEY_CAMERA_ENABLED = "camera_enabled"
    private const val KEY_MESSAGE_ENABLED = "message_enabled"
    private const val KEY_LAST_TAB = "last_tab"
    private const val KEY_LAST_TAB_NAME = "last_tab_name"
    private const val KEY_LOCALE_INITIALIZED = "locale_initialized"

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /** Media (now playing + controls, :8766). A remembered setting: survives reboots. */
    fun mediaEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_MEDIA_ENABLED, false)

    fun setMediaEnabled(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_MEDIA_ENABLED, value).apply()

    /**
     * Camera (:8768). A remembered setting, but Android only lets the camera service run
     * once the app has been opened — after a reboot it waits for that.
     */
    fun cameraEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_CAMERA_ENABLED, false)

    fun setCameraEnabled(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_CAMERA_ENABLED, value).apply()

    /**
     * Message (Gmail + LINE / Discord, :8769) — the parent switch. A remembered setting:
     * survives reboots. Which sources are read is set by the child switches in
     * MessagePrefs; they only take effect while this is on.
     */
    fun messageEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_MESSAGE_ENABLED, false)

    fun setMessageEnabled(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_MESSAGE_ENABLED, value).apply()

    /**
     * Whether anything hosted by [BridgeService] is switched on — decides whether the
     * always-on service runs at all (on every sync, after a reboot, when the app opens).
     * Every remembered feature the service hosts must be listed here.
     */
    fun anyServiceFeatureEnabled(ctx: Context): Boolean = mediaEnabled(ctx) || messageEnabled(ctx)

    /**
     * Which tab was open last, by name ("media" / "message" / "camera") so a change in
     * the tab order does not reopen a different tab. Up to v0.1.11 this was the tab's
     * position in the old order (0 = Media, 1 = Camera, 2 = Message), read once here.
     */
    fun lastTab(ctx: Context): String {
        val p = prefs(ctx)
        p.getString(KEY_LAST_TAB_NAME, null)?.let { return it }
        return when (p.getInt(KEY_LAST_TAB, 0)) {
            1 -> "camera"
            2 -> "message"
            else -> "media"
        }
    }

    fun setLastTab(ctx: Context, name: String) =
        prefs(ctx).edit().putString(KEY_LAST_TAB_NAME, name).remove(KEY_LAST_TAB).apply()

    /** Set once the app language has been defaulted to English on first launch. */
    fun localeInitialized(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_LOCALE_INITIALIZED, false)

    fun setLocaleInitialized(ctx: Context) =
        prefs(ctx).edit().putBoolean(KEY_LOCALE_INITIALIZED, true).apply()
}
