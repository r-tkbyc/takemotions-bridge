package com.takemotions.bridge.ui

import android.content.Context
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import com.takemotions.bridge.R
import com.takemotions.bridge.core.BridgeService
import com.takemotions.bridge.core.Ports
import com.takemotions.bridge.core.Prefs
import com.takemotions.bridge.core.ServeState
import com.takemotions.bridge.media.MediaHub

/**
 * The Media tab: switch → description → status → settings, as on every tab.
 *
 * The Media switch is a remembered setting (it survives reboots). Captions get their
 * own switch in this tab once they move over, independent of this one — same as
 * Media Bridge.
 */
class MediaPanel(
    private val ctx: Context,
    root: View,
    private val ensurePostNotifPermission: () -> Unit,
) {
    private val mediaSwitch: SwitchCompat = root.findViewById(R.id.mediaSwitch)
    private val serveText: TextView = root.findViewById(R.id.mediaServeText)
    private val accessText: TextView = root.findViewById(R.id.mediaAccessText)
    private val accessBtn: Button = root.findViewById(R.id.mediaAccessBtn)
    private val bgText: TextView = root.findViewById(R.id.mediaBgText)
    private val bgBtn: Button = root.findViewById(R.id.mediaBgBtn)
    private val nowPlayingText: TextView = root.findViewById(R.id.nowPlayingText)

    private var syncing = false

    init {
        mediaSwitch.setOnCheckedChangeListener { _, checked ->
            if (syncing) return@setOnCheckedChangeListener
            Prefs.setMediaEnabled(ctx, checked)
            if (checked) {
                ensurePostNotifPermission()
                if (!SystemAccess.hasNotificationAccess(ctx)) {
                    SystemAccess.openNotificationAccessSettings(ctx)
                }
            }
            BridgeService.sync(ctx)
            update()
        }
        accessBtn.setOnClickListener { SystemAccess.openNotificationAccessSettings(ctx) }
        bgBtn.setOnClickListener { SystemAccess.requestIgnoreBatteryOptimizations(ctx) }
        root.findViewById<Button>(R.id.mediaAppSettingsBtn)
            .setOnClickListener { SystemAccess.openAppSettings(ctx) }
    }

    fun update() {
        val enabled = Prefs.mediaEnabled(ctx)
        val access = SystemAccess.hasNotificationAccess(ctx)

        syncing = true
        mediaSwitch.isChecked = enabled
        syncing = false

        serveText.text = serveLine(enabled)

        accessText.text = ctx.getString(
            if (access) R.string.access_granted else R.string.access_missing
        )
        accessBtn.visibility = if (access) View.GONE else View.VISIBLE

        val bgOk = SystemAccess.isIgnoringBatteryOptimizations(ctx)
        bgText.text = ctx.getString(if (bgOk) R.string.bg_allowed else R.string.bg_restricted)
        bgBtn.visibility = if (bgOk) View.GONE else View.VISIBLE

        nowPlayingText.text = when {
            !enabled -> ctx.getString(R.string.np_off)
            !access -> ctx.getString(R.string.np_no_access)
            else -> nowPlayingLine()
        }
    }

    private fun serveLine(enabled: Boolean): String {
        if (!enabled) return ctx.getString(R.string.serve_off)
        val slot = BridgeService.media
        return when (slot.state) {
            ServeState.SERVING -> ctx.getString(R.string.serve_on, slot.port)
            ServeState.PORT_BUSY ->
                if (SystemAccess.isInstalled(ctx, Ports.OLD_MEDIA_PACKAGE)) {
                    ctx.getString(R.string.serve_busy_old, slot.port, Ports.OLD_MEDIA_NAME)
                } else {
                    ctx.getString(R.string.serve_busy, slot.port)
                }
            ServeState.ERROR -> ctx.getString(R.string.serve_error, slot.error ?: "?")
            // Switched on a moment ago; the service is still coming up.
            ServeState.OFF -> ctx.getString(R.string.serve_starting)
        }
    }

    private fun nowPlayingLine(): String {
        val j = MediaHub.currentJson(ctx)
        val state = j.optString("state", "none")
        if (state == "none") return ctx.getString(R.string.np_nothing)
        val stateLabel = when (state) {
            "playing" -> ctx.getString(R.string.np_state_playing)
            "paused" -> ctx.getString(R.string.np_state_paused)
            "buffering" -> ctx.getString(R.string.np_state_buffering)
            "stopped" -> ctx.getString(R.string.np_state_stopped)
            else -> state
        }
        val app = j.optString("app")
        val title = j.optString("title").ifBlank { ctx.getString(R.string.np_no_title) }
        val artist = j.optString("artist")
        val live = if (j.optBoolean("live")) " " + ctx.getString(R.string.np_live) else ""
        return "[$stateLabel] $app$live\n$title" + if (artist.isNotBlank()) " — $artist" else ""
    }
}
