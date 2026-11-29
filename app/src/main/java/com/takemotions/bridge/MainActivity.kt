package com.takemotions.bridge

import android.Manifest
import android.app.LocaleManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.LocaleList
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.tabs.TabLayout
import com.takemotions.bridge.core.BridgeService
import com.takemotions.bridge.core.Prefs
import com.takemotions.bridge.caption.CaptureService
import com.takemotions.bridge.message.MailSync
import com.takemotions.bridge.ui.CameraPanel
import com.takemotions.bridge.ui.CaptionsPanel
import com.takemotions.bridge.ui.MediaPanel
import com.takemotions.bridge.ui.MessagePanel
import com.takemotions.bridge.ui.SystemAccess

/**
 * The one screen: app name, version and language switch on top, then one tab per
 * feature (Media / Message / Camera). Each tab reads top to bottom as
 * switch → description → status → settings.
 *
 * Camera sits last: it only serves SelfieFinder, a beta-only glasses app not meant for
 * public release, so it comes after the two general features (user's call, v0.1.12).
 */
class MainActivity : AppCompatActivity() {

    /** Tab bodies in tab order: [TAB_MEDIA], [TAB_MESSAGE], [TAB_CAMERA]. */
    private lateinit var panels: List<View>
    private lateinit var media: MediaPanel
    private lateinit var captions: CaptionsPanel
    private lateinit var message: MessagePanel

    /** Android 10+ only (CameraX + MediaStore DCIM without storage permission). */
    private var camera: CameraPanel? = null

    private val uiHandler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            updateUi()
            // Captions and an open camera preview change by the second; the rest does not.
            val fast = CaptureService.isRunning ||
                (panels[TAB_CAMERA].visibility == View.VISIBLE && camera?.cameraOpen() == true)
            uiHandler.postDelayed(this, if (fast) REFRESH_FAST_MS else REFRESH_MS)
        }
    }

    private val postNotifLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MailSync.init(this)
        // English is the base language: what the app shows until the user picks Japanese
        // in the header — even on a phone set to Japanese. Set once, through Android's
        // per-app language, so from then on the choice is the user's (it also shows in
        // Android 13+ Settings > App languages).
        if (!Prefs.localeInitialized(this)) applyDefaultLanguage(0)
        // Light only, like every TakeMotions companion; the cards are fixed light greys.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            // The keyboard (Message: Gmail address / app password) pushes the tab up
            // instead of covering the field being typed in.
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }

        findViewById<TextView>(R.id.versionText).text = "v${appVersion()}"
        setUpLanguageSwitch()

        panels = listOf(
            findViewById(R.id.tabMedia),
            findViewById(R.id.tabMessage),
            findViewById(R.id.tabCamera),
        )
        media = MediaPanel(this, panels[TAB_MEDIA], ::ensurePostNotifPermission)
        captions = CaptionsPanel(this, panels[TAB_MEDIA], ::ensurePostNotifPermission)
        message = MessagePanel(this, panels[TAB_MESSAGE], ::ensurePostNotifPermission)
        val cameraSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        if (cameraSupported) {
            camera = CameraPanel(this, panels[TAB_CAMERA], ::ensurePostNotifPermission)
        }
        findViewById<View>(R.id.cameraContent).visibility = if (cameraSupported) View.VISIBLE else View.GONE
        findViewById<View>(R.id.cameraUnsupported).visibility = if (cameraSupported) View.GONE else View.VISIBLE
        setUpTabs()
    }

    override fun onResume() {
        super.onResume()
        // Behind BootReceiver: if a switch says on but the service is not running
        // (killed, or a reboot the receiver missed), opening the app puts it back.
        if (Prefs.anyServiceFeatureEnabled(this) && !BridgeService.isRunning) {
            BridgeService.sync(this)
        }
        // Access is granted but the listener is not bound: Xiaomi does this after an app
        // update, and then no notification reaches Message at all (moved over from
        // Message Bridge).
        if (Prefs.anyServiceFeatureEnabled(this)) SystemAccess.rebindListenerIfDropped(this)
        // The camera service may only start while this screen is open — this is when.
        camera?.selfHeal()
        uiHandler.post(refresh)
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(refresh)
    }

    private fun updateUi() {
        // Only the visible tab polls; the others are refreshed when shown.
        if (panels[TAB_MEDIA].visibility == View.VISIBLE) {
            media.update()
            captions.update()
        }
        if (panels[TAB_MESSAGE].visibility == View.VISIBLE) message.update()
        if (panels[TAB_CAMERA].visibility == View.VISIBLE) camera?.update()
    }

    // ---- tabs -------------------------------------------------------------------

    private fun setUpTabs() {
        val tabs = findViewById<TabLayout>(R.id.tabs)
        tabs.addTab(tabs.newTab().setText(R.string.tab_media))
        tabs.addTab(tabs.newTab().setText(R.string.tab_message))
        tabs.addTab(tabs.newTab().setText(R.string.tab_camera))

        val start = TAB_NAMES.indexOf(Prefs.lastTab(this)).coerceAtLeast(TAB_MEDIA)
        showTab(start)
        tabs.getTabAt(start)?.select()
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                showTab(tab.position)
                Prefs.setLastTab(this@MainActivity, TAB_NAMES[tab.position])
                updateUi()
            }

            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
    }

    private fun showTab(index: Int) {
        panels.forEachIndexed { i, v -> v.visibility = if (i == index) View.VISIBLE else View.GONE }
    }

    // ---- language ---------------------------------------------------------------

    /** "EN | 日本語" in the header; the current one is dark, the other dim and tappable. */
    private fun setUpLanguageSwitch() {
        // What the screen is actually drawn in — not the stored choice, which is empty
        // when the user resets it to "system default" in Android's settings.
        val isJa = resources.configuration.locales[0].language == "ja"
        val en = findViewById<TextView>(R.id.langEn)
        val ja = findViewById<TextView>(R.id.langJa)
        en.alpha = if (isJa) DIM_ALPHA else 1f
        ja.alpha = if (isJa) 1f else DIM_ALPHA
        en.setOnClickListener { if (isJa) setAppLanguage("en") }
        ja.setOnClickListener { if (!isJa) setAppLanguage("ja") }
    }

    /** Android's per-app language: remembered, and the screen redraws in it at once. */
    private fun setAppLanguage(tag: String) {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
    }

    /**
     * First launch only: switch the app to [DEFAULT_LANGUAGE].
     *
     * Android 13+: wait for AppCompat's one-time locale sync first. On the first launch
     * after an install, AppCompat (autoStoreLocales, kept for Android 12 and below) starts a
     * background "sync stored locales to the framework". It can see no app language yet and
     * write its own empty record to the framework — after our "en", wiping it, so the app
     * opened in the phone's language (v1.0.0 on a fresh install). The sync enables
     * [APP_LOCALES_SYNC_MARKER] as its last step, so once that component is enabled nothing
     * overwrites us any more. Checked every 100 ms, at most ~3 s, then set anyway.
     */
    private fun applyDefaultLanguage(tries: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (!appCompatLocaleSyncDone() && tries < LOCALE_SYNC_MAX_TRIES) {
                uiHandler.postDelayed({ applyDefaultLanguage(tries + 1) }, LOCALE_SYNC_POLL_MS)
                return
            }
            Prefs.setLocaleInitialized(this)
            setFrameworkLanguage(DEFAULT_LANGUAGE)
        } else {
            // Below Android 13 AppCompat keeps the language itself; nothing to wait for.
            Prefs.setLocaleInitialized(this)
            setAppLanguage(DEFAULT_LANGUAGE)
        }
    }

    private fun appCompatLocaleSyncDone(): Boolean =
        packageManager.getComponentEnabledSetting(
            ComponentName(this, APP_LOCALES_SYNC_MARKER),
        ) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /**
     * The per-app language straight on Android 13+'s LocaleManager. Needs no live activity,
     * so it still lands if this screen was closed while [applyDefaultLanguage] waited.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun setFrameworkLanguage(tag: String) {
        applicationContext.getSystemService(LocaleManager::class.java)?.applicationLocales =
            LocaleList.forLanguageTags(tag)
    }

    // ---- helpers ----------------------------------------------------------------

    private fun ensurePostNotifPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            postNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    @Suppress("DEPRECATION")
    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (_: Exception) {
        ""
    }

    private companion object {
        const val TAB_MEDIA = 0
        const val TAB_MESSAGE = 1
        const val TAB_CAMERA = 2

        /** Stored names of the tabs, in tab order (see [Prefs.lastTab]). */
        val TAB_NAMES = listOf("media", "message", "camera")

        const val REFRESH_MS = 1500L
        const val REFRESH_FAST_MS = 300L
        const val DIM_ALPHA = 0.4f
        const val DEFAULT_LANGUAGE = "en"
        // AppCompat enables this (declared in the manifest, disabled) once it has synced
        // its stored app language to the framework — see applyDefaultLanguage().
        const val APP_LOCALES_SYNC_MARKER = "androidx.appcompat.app.AppLocalesMetadataHolderService"
        const val LOCALE_SYNC_POLL_MS = 100L
        const val LOCALE_SYNC_MAX_TRIES = 30
    }
}
