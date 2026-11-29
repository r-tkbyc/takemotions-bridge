package com.takemotions.bridge.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.textfield.TextInputEditText
import com.takemotions.bridge.R
import com.takemotions.bridge.core.BridgeService
import com.takemotions.bridge.core.NotificationAccessService
import com.takemotions.bridge.core.Ports
import com.takemotions.bridge.core.Prefs
import com.takemotions.bridge.core.ServeState
import com.takemotions.bridge.message.ChatCapture
import com.takemotions.bridge.message.ChatStore
import com.takemotions.bridge.message.GmailClient
import com.takemotions.bridge.message.MailSync
import com.takemotions.bridge.message.MessageHttpServer
import com.takemotions.bridge.message.MessagePrefs
import com.takemotions.bridge.message.MessageStore
import java.text.DateFormat
import java.util.Date

/**
 * The Message tab (moved over from Message Bridge v0.1.7): switch → description →
 * status → settings, as on every tab.
 *
 * The Message switch is a remembered setting (it survives reboots) and opens :8769. The
 * child switches under Settings pick what is read — Gmail, LINE, Discord — and only take
 * effect while Message is on; all start off. Everything else is as in Message Bridge:
 * Gmail accounts (each added with a test that shows what the Primary filter picks), the
 * key for My Message Hub, and the test helpers.
 */
class MessagePanel(
    private val activity: AppCompatActivity,
    root: View,
    private val ensurePostNotifPermission: () -> Unit,
) {
    private val messageSwitch: SwitchCompat = root.findViewById(R.id.messageSwitch)
    private val serveText: TextView = root.findViewById(R.id.messageServeText)
    private val readoutText: TextView = root.findViewById(R.id.messageReadoutText)
    private val accessText: TextView = root.findViewById(R.id.messageAccessText)
    private val accessBtn: Button = root.findViewById(R.id.messageAccessBtn)
    private val bgText: TextView = root.findViewById(R.id.messageBgText)
    private val bgBtn: Button = root.findViewById(R.id.messageBgBtn)
    private val childNote: TextView = root.findViewById(R.id.messageChildNote)

    private val gmailSwitch: SwitchCompat = root.findViewById(R.id.gmailSwitch)
    private val accountList: LinearLayout = root.findViewById(R.id.accountList)
    private val formTitle: TextView = root.findViewById(R.id.formTitle)
    private val emailInput: TextInputEditText = root.findViewById(R.id.emailInput)
    private val passwordInput: TextInputEditText = root.findViewById(R.id.passwordInput)
    private val saveBtn: Button = root.findViewById(R.id.saveBtn)
    private val accountText: TextView = root.findViewById(R.id.accountText)
    private val checkBtn: Button = root.findViewById(R.id.checkBtn)
    private val loadBtn: Button = root.findViewById(R.id.loadBtn)
    private val testText: TextView = root.findViewById(R.id.testText)

    private val lineSwitch: SwitchCompat = root.findViewById(R.id.lineSwitch)
    private val discordSwitch: SwitchCompat = root.findViewById(R.id.discordSwitch)
    private val chatText: TextView = root.findViewById(R.id.chatText)
    private val chatTrayBtn: Button = root.findViewById(R.id.chatTrayBtn)

    private val keyText: TextView = root.findViewById(R.id.keyText)

    private var syncing = false

    /** Account addresses the rows in [accountList] were built for (rebuilt only when this changes). */
    private var shownAccounts: List<String>? = null
    private val timeFormat: DateFormat by lazy { DateFormat.getTimeInstance(DateFormat.MEDIUM) }

    private val ctx: Context get() = activity

    init {
        keyText.text = MessagePrefs.accessKey(ctx)

        messageSwitch.setOnCheckedChangeListener { _, checked ->
            if (syncing) return@setOnCheckedChangeListener
            Prefs.setMessageEnabled(ctx, checked)
            if (checked) ensurePostNotifPermission()
            BridgeService.sync(ctx)
            update()
        }

        gmailSwitch.setOnCheckedChangeListener { _, checked ->
            if (syncing) return@setOnCheckedChangeListener
            MessagePrefs.setGmailEnabled(ctx, checked)
            BridgeService.sync(ctx) // starts / stops the 15-minute safety check
            if (checked) MailSync.requestCheck("Gmail switched on")
            update()
        }
        lineSwitch.setOnCheckedChangeListener { _, checked -> onChatSwitch(checked) { MessagePrefs.setLineEnabled(ctx, it) } }
        discordSwitch.setOnCheckedChangeListener { _, checked -> onChatSwitch(checked) { MessagePrefs.setDiscordEnabled(ctx, it) } }

        accessBtn.setOnClickListener { SystemAccess.openNotificationAccessSettings(ctx) }
        bgBtn.setOnClickListener { SystemAccess.requestIgnoreBatteryOptimizations(ctx) }
        root.findViewById<Button>(R.id.messageAppSettingsBtn)
            .setOnClickListener { SystemAccess.openAppSettings(ctx) }

        saveBtn.setOnClickListener { testAndSave() }
        checkBtn.setOnClickListener {
            MailSync.requestCheck("app screen")
            update()
        }
        loadBtn.setOnClickListener { loadNewest() }
        root.findViewById<Button>(R.id.clearBtn).setOnClickListener {
            MessageStore.clear(ctx)
            testText.text = ctx.getString(R.string.gmail_cleared)
        }

        chatTrayBtn.setOnClickListener { readTray() }
        root.findViewById<Button>(R.id.chatClearBtn).setOnClickListener {
            ChatStore.clear(ctx)
            update()
        }

        root.findViewById<Button>(R.id.copyKeyBtn).setOnClickListener { copyKey() }
        root.findViewById<Button>(R.id.newKeyBtn).setOnClickListener { confirmNewKey() }
    }

    /** LINE / Discord: reading their text needs notification access, so ask for it right away. */
    private fun onChatSwitch(checked: Boolean, store: (Boolean) -> Unit) {
        if (syncing) return
        store(checked)
        if (checked) {
            if (!SystemAccess.hasNotificationAccess(ctx)) {
                SystemAccess.openNotificationAccessSettings(ctx)
            } else {
                NotificationAccessService.captureTray()
            }
        }
        update()
    }

    fun update() {
        val enabled = Prefs.messageEnabled(ctx)
        syncing = true
        messageSwitch.isChecked = enabled
        gmailSwitch.isChecked = MessagePrefs.gmailEnabled(ctx)
        lineSwitch.isChecked = MessagePrefs.lineEnabled(ctx)
        discordSwitch.isChecked = MessagePrefs.discordEnabled(ctx)
        syncing = false
        // The child switches only mean something while Message is on.
        listOf(gmailSwitch, lineSwitch, discordSwitch).forEach { it.isEnabled = enabled }
        childNote.visibility = if (enabled) View.GONE else View.VISIBLE

        serveText.text = serveLine(enabled)
        readoutText.text = readout(enabled)

        val access = SystemAccess.hasNotificationAccess(ctx)
        accessText.text = ctx.getString(
            when {
                !access -> R.string.access_missing
                NotificationAccessService.connected -> R.string.access_granted
                else -> R.string.access_not_connected
            }
        )
        accessBtn.visibility = if (access && NotificationAccessService.connected) View.GONE else View.VISIBLE

        val bgOk = SystemAccess.isIgnoringBatteryOptimizations(ctx)
        bgText.text = ctx.getString(if (bgOk) R.string.bg_allowed else R.string.bg_restricted)
        bgBtn.visibility = if (bgOk) View.GONE else View.VISIBLE

        val gmailOn = MessagePrefs.gmailActive(ctx)
        checkBtn.isEnabled = gmailOn
        loadBtn.isEnabled = gmailOn
        // Same rule for the tray read: greyed out unless LINE or Discord is actually reading.
        chatTrayBtn.isEnabled = MessagePrefs.active(ctx) && MessagePrefs.chatCaptureAny(ctx)

        renderAccounts(MessagePrefs.accounts(ctx))
        renderChats()
    }

    private fun serveLine(enabled: Boolean): String {
        if (!enabled) return ctx.getString(R.string.serve_off)
        val slot = BridgeService.message
        return when (slot.state) {
            ServeState.SERVING -> ctx.getString(R.string.serve_on, slot.port)
            ServeState.PORT_BUSY ->
                if (SystemAccess.isInstalled(ctx, Ports.OLD_MESSAGE_PACKAGE)) {
                    ctx.getString(R.string.serve_busy_old, slot.port, Ports.OLD_MESSAGE_NAME)
                } else {
                    ctx.getString(R.string.serve_busy, slot.port)
                }
            ServeState.ERROR -> ctx.getString(R.string.serve_error, slot.error ?: "?")
            // Switched on a moment ago; the service is still coming up.
            ServeState.OFF -> ctx.getString(R.string.serve_starting)
        }
    }

    /** What Message holds and when it last talked to Gmail / the glasses. */
    private fun readout(enabled: Boolean): String = buildString {
        if (!enabled) {
            append(ctx.getString(R.string.msg_readout_off))
            return@buildString
        }
        append(
            when {
                !MessagePrefs.gmailEnabled(ctx) -> ctx.getString(R.string.msg_gmail_off)
                !MessagePrefs.isConfigured(ctx) -> ctx.getString(R.string.msg_no_accounts)
                MailSync.lastCheckAt == 0L -> ctx.getString(R.string.msg_checked_never)
                else -> ctx.getString(R.string.msg_checked, time(MailSync.lastCheckAt)) +
                    (MailSync.lastReason?.let { " ($it)" } ?: "")
            }
        )
        append('\n')
        val held = MessageStore.all(ctx)
        val newest = held.firstOrNull()?.let { ctx.getString(R.string.msg_newest, time(it.date)) } ?: ""
        append(ctx.getString(R.string.msg_held, held.size, ChatStore.all(ctx).size)).append(newest)
        append('\n')
        val srv = BridgeService.message.current as? MessageHttpServer
        if (srv == null || srv.lastAuthorizedAt == 0L) {
            append(ctx.getString(R.string.msg_glasses_never))
        } else {
            append(ctx.getString(R.string.msg_glasses_last, time(srv.lastAuthorizedAt)))
        }
        val refused = srv?.rejected ?: 0L
        if (refused > 0) append(ctx.getString(R.string.msg_refused, refused))
    }

    // ---- Gmail accounts ---------------------------------------------------------

    /** Tests the address + app password first; only a working account is saved. */
    private fun testAndSave() {
        val email = MessagePrefs.normalizeEmail(emailInput.text?.toString().orEmpty())
        val typed = MessagePrefs.normalizePassword(passwordInput.text?.toString().orEmpty())
        if (!email.contains('@')) {
            accountText.text = ctx.getString(R.string.gmail_enter_address)
            return
        }
        val existing = MessagePrefs.account(ctx, email)
        if (existing == null && MessagePrefs.accounts(ctx).size >= MessagePrefs.MAX_ACCOUNTS) {
            accountText.text = ctx.getString(R.string.gmail_too_many, MessagePrefs.MAX_ACCOUNTS)
            return
        }
        val password = typed.ifEmpty { if (existing != null) MessagePrefs.password(ctx, email) else null }
        if (password.isNullOrEmpty()) {
            accountText.text = ctx.getString(R.string.gmail_enter_password)
            return
        }

        saveBtn.isEnabled = false
        accountText.text = ctx.getString(R.string.gmail_connecting, email)
        MailSync.test(email, password) { result ->
            saveBtn.isEnabled = true
            result
                .onSuccess { r ->
                    val added = MessagePrefs.saveAccount(ctx, email, password)
                    MailSync.accountChanged(email)
                    emailInput.setText("")
                    passwordInput.setText("")
                    accountText.text = ctx.getString(
                        if (added) R.string.gmail_added else R.string.gmail_updated, email
                    ) + "\n" + describe(r)
                    // A new account records where its inbox is now, so only later mail counts
                    // as new. (With Gmail off this happens when it is switched on.)
                    MailSync.requestCheck("account saved")
                }
                .onFailure { accountText.text = ctx.getString(R.string.gmail_failed, email, it.message ?: "") }
            update()
        }
    }

    private fun describe(r: GmailClient.TestResult): String = buildString {
        append(ctx.getString(R.string.gmail_test_connected, "%,d".format(r.inboxTotal))).append('\n')
        append(ctx.getString(R.string.gmail_test_primary, r.primaryInSample, r.sampled)).append('\n')
        append('\n').append(ctx.getString(R.string.gmail_test_newest_primary)).append('\n')
        if (r.latestPrimary.isEmpty()) append("  ").append(ctx.getString(R.string.gmail_test_none)).append('\n')
        r.latestPrimary.forEach { append("  • ${it.take(40)}\n") }
        append('\n').append(ctx.getString(R.string.gmail_test_newest_other)).append('\n')
        if (r.latestOther.isEmpty()) append("  ").append(ctx.getString(R.string.gmail_test_none)).append('\n')
        r.latestOther.forEach { append("  • ${it.take(40)}\n") }
        append('\n').append(ctx.getString(R.string.gmail_test_compare))
    }

    private fun confirmRemove(email: String) {
        AlertDialog.Builder(activity)
            .setTitle(ctx.getString(R.string.gmail_remove_title, email))
            .setMessage(R.string.gmail_remove_msg)
            .setPositiveButton(R.string.gmail_remove_btn) { _, _ ->
                MessagePrefs.removeAccount(ctx, email)
                MessageStore.removeAccount(ctx, email)
                MailSync.accountChanged(email)
                accountText.text = ctx.getString(R.string.gmail_removed, email)
                update()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Rebuilds the rows only when the set of accounts changes; refreshes their text every time. */
    private fun renderAccounts(accounts: List<com.takemotions.bridge.message.Account>) {
        val emails = accounts.map { it.email }
        if (emails != shownAccounts) {
            shownAccounts = emails
            accountList.removeAllViews()
            for (email in emails) {
                val row = LayoutInflater.from(activity).inflate(R.layout.item_account, accountList, false)
                row.tag = email
                row.findViewById<Button>(R.id.accountRowRemove).setOnClickListener { confirmRemove(email) }
                accountList.addView(row)
            }
        }
        for (i in 0 until accountList.childCount) {
            val row = accountList.getChildAt(i)
            val email = row.tag as String
            row.findViewById<TextView>(R.id.accountRowText).text = "$email\n${accountLine(email)}"
        }
        formTitle.text = when {
            accounts.size >= MessagePrefs.MAX_ACCOUNTS -> ctx.getString(R.string.gmail_form_full, MessagePrefs.MAX_ACCOUNTS)
            accounts.isEmpty() -> ctx.getString(R.string.gmail_form_first)
            else -> ctx.getString(R.string.gmail_form_another)
        }
    }

    private fun accountLine(email: String): String {
        val s = MailSync.status(email)
        return when (s.state) {
            MailSync.State.IDLE -> ctx.getString(R.string.acct_idle)
            MailSync.State.CHECKING -> ctx.getString(R.string.acct_checking)
            MailSync.State.OK -> ctx.getString(R.string.acct_ok, time(s.lastCheck)) +
                (if (s.lastAdded > 0) " · +${s.lastAdded}" else "")
            // The error text is the same one My Message Hub shows (it travels in /messages).
            MailSync.State.ERROR -> ctx.getString(R.string.acct_error, s.error ?: "?")
        }
    }

    private fun loadNewest() {
        if (!MessagePrefs.isConfigured(ctx)) {
            testText.text = ctx.getString(R.string.gmail_need_account)
            return
        }
        loadBtn.isEnabled = false
        testText.text = ctx.getString(R.string.gmail_loading)
        MailSync.loadLatest(3) { result ->
            loadBtn.isEnabled = true
            testText.text = result.fold(
                { n -> ctx.getString(R.string.gmail_loaded, n, MessageStore.count(ctx)) },
                { "✕ ${it.message}" },
            )
        }
    }

    // ---- LINE / Discord ---------------------------------------------------------

    private fun readTray() {
        val anyOn = MessagePrefs.active(ctx) && MessagePrefs.chatCaptureAny(ctx)
        val n = if (anyOn) NotificationAccessService.captureTray() else null
        Toast.makeText(
            activity,
            when {
                !anyOn -> ctx.getString(R.string.chat_tray_need_on)
                n == null -> ctx.getString(R.string.chat_tray_not_connected)
                else -> ctx.getString(R.string.chat_tray_new, n)
            },
            Toast.LENGTH_SHORT,
        ).show()
        update()
    }

    /**
     * The test readout: for each of the newest messages, how long it is and which part of the
     * notification it came from — to see whether long messages arrive whole.
     */
    private fun renderChats() {
        val text = buildString {
            append(
                when {
                    !MessagePrefs.chatCaptureAny(ctx) -> ctx.getString(R.string.chat_off)
                    !Prefs.messageEnabled(ctx) -> ctx.getString(R.string.chat_parent_off)
                    !MessagePrefs.active(ctx) -> ctx.getString(R.string.chat_resting)
                    !NotificationAccessService.connected -> ctx.getString(R.string.chat_not_connected)
                    else -> ctx.getString(R.string.chat_on)
                }
            )
            val all = ChatStore.all(ctx)
            if (all.isNotEmpty()) {
                val bySource = all.groupingBy { ChatCapture.label(it.source) }.eachCount()
                append(ctx.getString(R.string.chat_kept, all.size, bySource.entries.joinToString(", ") { "${it.key} ${it.value}" }))
            }
            ChatCapture.lastEvent?.let { append('\n').append(ctx.getString(R.string.chat_last, it)) }
            for (m in all.take(5)) {
                append("\n\n")
                append(ChatCapture.label(m.source))
                if (m.conversation.isNotEmpty()) append(" · ${m.conversation}")
                append(" · ${m.sender.ifEmpty { "?" }} · ${time(m.date)}\n")
                append(ctx.getString(R.string.chat_detail, "%,d".format(m.length), m.via, len(m.notifTextLen), len(m.notifBigTextLen)))
                append('\n').append(preview(m.text))
            }
        }
        if (chatText.text.toString() != text) chatText.text = text
    }

    private fun len(n: Int): String = if (n < 0) "—" else "%,d".format(n)

    /** First and last 20 characters, so the end of a long message can be checked. */
    private fun preview(s: String): String {
        val one = s.replace('\n', ' ')
        val cps = one.codePoints().toArray()
        if (cps.size <= 44) return "「$one」"
        val head = String(cps, 0, 20)
        val tail = String(cps, cps.size - 20, 20)
        return "「$head … $tail」"
    }

    // ---- Key --------------------------------------------------------------------

    private fun copyKey() {
        val cm = ctx.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText(ctx.getString(R.string.key_label), MessagePrefs.accessKey(ctx))
        // Android 13+: keep the key out of the clipboard preview.
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
        cm.setPrimaryClip(clip)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(activity, R.string.key_copied, Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmNewKey() {
        AlertDialog.Builder(activity)
            .setTitle(R.string.key_new_title)
            .setMessage(R.string.key_new_msg)
            .setPositiveButton(R.string.key_new_confirm) { _, _ -> keyText.text = MessagePrefs.newAccessKey(ctx) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun time(ms: Long): String = timeFormat.format(Date(ms))
}
