package com.takemotions.bridge.message

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import jakarta.mail.AuthenticationFailedException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Runs every Gmail operation on one background thread, one at a time. (Moved over from
 * Message Bridge v0.1.7 unchanged, apart from the settings it reads.)
 *
 * A check (= every saved account, one after another) is requested by: the Gmail
 * notification doorbell ([NotificationAccessService] — it can't tell which account the mail is
 * for, so all are checked), the glasses app (/messages when the last check is stale, or
 * /check), the periodic safety net while the bridge runs, and the app screen. Requests
 * that arrive while one is already waiting are folded into it; one that arrives during a
 * check runs once more right after.
 */
object MailSync {
    enum class State { IDLE, CHECKING, OK, ERROR }

    /** Last result for one account, shown on the app screen and sent to the glasses app. */
    data class AccountStatus(
        val state: State = State.IDLE,
        val lastCheck: Long = 0L,
        val lastOk: Long = 0L,
        val error: String? = null,
        val lastAdded: Int = 0,
    )

    /** The Gmail app posted (or updated) a notification: a new mail just arrived somewhere. */
    const val REASON_DOORBELL = "Gmail notification"
    /** A Gmail notification went away: maybe read, archived or deleted in Gmail. */
    const val REASON_CLEARED = "Gmail notification cleared"

    /** Safety net for notifications that never come (Gmail notifications off, OEM quirks). */
    const val PERIODIC_MS = 15 * 60_000L
    /** /messages triggers a check when the last one is older than this. */
    const val STALE_MS = 60_000L
    /** A doorbell check that found nothing looks once more after this (IMAP lagging the push). */
    private const val RETRY_AFTER_EMPTY_MS = 20_000L
    /**
     * A "notification cleared" check that saw no mail turn read or leave the inbox looks once
     * more after this: the Gmail app clears its notification the moment a mail is opened
     * (or archived / deleted from the notification), but tells the server a moment later
     * (longer on a weak connection).
     */
    private const val RETRY_AFTER_NO_READ_MS = 15_000L
    /** Upper bound for keeping the CPU awake for one requested check (released earlier when done). */
    private const val WAKE_MS = 60_000L
    private const val TAG = "MailSync"

    @Volatile var lastCheckAt = 0L; private set
    @Volatile var lastReason: String? = null; private set
    @Volatile var checks = 0L; private set
    private val statuses = ConcurrentHashMap<String, AccountStatus>()

    private lateinit var app: Context
    private var wakeLock: PowerManager.WakeLock? = null
    private val executor = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "mail-sync") }
    private val main = Handler(Looper.getMainLooper())

    private val lock = Any()
    private var scheduled = false
    private var running = false
    private var again = false
    private var periodic: ScheduledFuture<*>? = null

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        wakeLock = (app.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TakeMotionsBridge:mail")
            .apply { setReferenceCounted(false) }
    }

    fun status(email: String): AccountStatus = statuses[email] ?: AccountStatus()

    fun requestCheck(reason: String, delayMs: Long = 0L) {
        synchronized(lock) {
            if (scheduled) return
            if (running) {
                again = true
                return
            }
            scheduled = true
        }
        // The doorbell may ring while the phone is asleep in a pocket: stay awake through the
        // debounce delay and the IMAP round trips (released in runCheck, capped at WAKE_MS).
        // The 15-minute safety check rides on whatever wakes the phone and needs no lock.
        if (reason != "periodic") wakeLock?.acquire(WAKE_MS)
        executor.schedule({ runCheck(reason) }, delayMs, TimeUnit.MILLISECONDS)
    }

    fun isStale(): Boolean = System.currentTimeMillis() - lastCheckAt > STALE_MS

    /** An account was added, re-saved or removed: forget its old status. */
    fun accountChanged(email: String) {
        statuses.remove(email)
    }

    fun startPeriodic() {
        synchronized(lock) {
            if (periodic != null) return
            periodic = executor.scheduleWithFixedDelay(
                { requestCheck("periodic") }, PERIODIC_MS, PERIODIC_MS, TimeUnit.MILLISECONDS,
            )
        }
    }

    fun stopPeriodic() {
        synchronized(lock) {
            periodic?.cancel(false)
            periodic = null
        }
    }

    /** Connection test from the app screen, before the account is saved. [done] runs on the main thread. */
    fun test(email: String, password: String, done: (Result<GmailClient.TestResult>) -> Unit) =
        runOnWorker(done) { GmailClient(email, password).test() }

    /** Test helper: put the newest [n] Primary mails of every account into the store now. */
    fun loadLatest(n: Int, done: (Result<Int>) -> Unit) = runOnWorker(done) {
        val accounts = MessagePrefs.accounts(app)
        if (accounts.isEmpty()) throw IllegalStateException("No Gmail account saved")
        accounts.sumOf { a -> MessageStore.add(app, client(a).fetchLatestPrimary(n)) }
    }

    // ---------------------------------------------------------------------------

    private fun client(a: Account): GmailClient {
        val pw = PasswordVault.decrypt(a.passwordEnc)
            ?: throw IllegalStateException("The saved app password can't be read — enter it again")
        return GmailClient(a.email, pw)
    }

    private fun <T> runOnWorker(done: (Result<T>) -> Unit, work: () -> T) {
        executor.execute {
            val r = try {
                Result.success(work())
            } catch (e: Exception) {
                Log.w(TAG, "operation failed: ${e.javaClass.simpleName}")
                Result.failure<T>(Exception(friendly(e), e))
            }
            main.post { done(r) }
        }
    }

    private fun runCheck(reason: String) {
        synchronized(lock) {
            scheduled = false
            running = true
        }
        var counts: Counts? = null
        try {
            counts = checkAll(reason)
        } finally {
            val rerun = synchronized(lock) {
                running = false
                again.also { again = false }
            }
            if (rerun) requestCheck("follow-up", 1_500L)
            else if (counts != null && counts.added == 0 && reason == REASON_DOORBELL) {
                requestCheck("$reason (retry)", RETRY_AFTER_EMPTY_MS)
            } else if (counts != null && counts.readChanged == 0 && counts.removed == 0 &&
                reason == REASON_CLEARED
            ) {
                requestCheck("$reason (retry)", RETRY_AFTER_NO_READ_MS)
            }
            synchronized(lock) {
                if (!scheduled && !running) wakeLock?.let { if (it.isHeld) it.release() }
            }
        }
    }

    /**
     * What one check changed: new mails kept, kept mails whose read-in-Gmail state flipped,
     * and kept mails dropped because they left the inbox.
     */
    private data class Counts(val added: Int, val readChanged: Int, val removed: Int)

    /** Totals over every account, or null when no account could be checked. */
    private fun checkAll(reason: String): Counts? {
        // Gmail is asked nothing unless the user has it on (Message on, Gmail on, not resting
        // behind the old Message Bridge) — whoever requested the check.
        if (!MessagePrefs.gmailActive(app)) return null
        val accounts = MessagePrefs.accounts(app)
        if (accounts.isEmpty()) return null
        lastReason = reason
        lastCheckAt = System.currentTimeMillis()
        checks++
        var added = 0
        var readChanged = 0
        var removed = 0
        var anyOk = false
        for (a in accounts) {
            val c = checkOne(a, reason) ?: continue
            anyOk = true
            added += c.added
            readChanged += c.readChanged
            removed += c.removed
        }
        return if (anyOk) Counts(added, readChanged, removed) else null
    }

    private fun checkOne(a: Account, reason: String): Counts? {
        val prev = status(a.email)
        statuses[a.email] = prev.copy(state = State.CHECKING)
        val now = System.currentTimeMillis()
        return try {
            // The kept mails of this account: is any of them read in Gmail by now, or out of the inbox?
            val known = MessageStore.all(app).filter { it.account == a.email }.mapNotNull { it.gmailMsgId }
            val r = client(a).fetchNew(a.uidValidity, a.lastUid, known)
            val added = MessageStore.add(app, r.messages)
            val readChanged = MessageStore.setRead(app, a.email, r.read)
            val removed = MessageStore.removeGone(app, a.email, r.gone)
            MessagePrefs.setCursor(app, a.email, r.uidValidity, r.lastUid)
            statuses[a.email] = AccountStatus(State.OK, now, System.currentTimeMillis(), null, added)
            // Counts only — never addresses, subjects or text.
            Log.i(
                TAG,
                "check ($reason): scanned ${r.scanned}, added $added, read changed $readChanged, " +
                    "removed $removed" + if (r.baselined) ", baseline set" else "",
            )
            Counts(added, readChanged, removed)
        } catch (e: Exception) {
            statuses[a.email] = prev.copy(state = State.ERROR, lastCheck = now, error = friendly(e))
            Log.w(TAG, "check ($reason) failed: ${e.javaClass.simpleName}")
            null
        }
    }

    /** Never includes the password; IMAP error texts don't echo it. */
    private fun friendly(e: Exception): String = when (e) {
        is AuthenticationFailedException ->
            "Sign-in failed — check the Gmail address and the app password"
        is IllegalStateException -> e.message ?: "Not set up"
        else -> {
            val cause = generateSequence<Throwable>(e) { it.cause }.firstOrNull { it is UnknownHostException }
            if (cause != null) "No internet connection"
            else e.message?.take(160) ?: e.javaClass.simpleName
        }
    }
}
