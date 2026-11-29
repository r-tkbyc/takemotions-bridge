package com.takemotions.bridge.message

import android.util.Log
import jakarta.mail.FetchProfile
import jakarta.mail.Flags
import jakarta.mail.Folder
import jakarta.mail.Message
import jakarta.mail.Session
import jakarta.mail.UIDFolder
import jakarta.mail.search.OrTerm
import jakarta.mail.search.SearchTerm
import org.eclipse.angus.mail.gimap.GmailFolder
import org.eclipse.angus.mail.gimap.GmailMessage
import org.eclipse.angus.mail.gimap.GmailMsgIdTerm
import org.eclipse.angus.mail.gimap.GmailRawSearchTerm
import org.eclipse.angus.mail.gimap.GmailSSLStore
import java.util.Properties

/**
 * Read-only Gmail over IMAP with an app password.
 *
 * Every call opens its own connection, opens INBOX with EXAMINE (read-only) and fetches
 * bodies with BODY.PEEK, so nothing is ever marked read, moved or deleted. Only mail in
 * the Primary tab counts: Gmail's own search, `X-GM-RAW "category:primary"`.
 *
 * Whether a mail was read in Gmail (\Seen) is only ever looked at, never changed.
 */
class GmailClient(private val email: String, private val password: String) {

    companion object {
        private const val TAG = "GmailClient"
        private const val HOST = "imap.gmail.com"
        private const val PORT = 993
        const val PRIMARY_QUERY = "category:primary"
        private const val CONNECT_TIMEOUT_MS = "15000"
        private const val IO_TIMEOUT_MS = "30000"
    }

    /** What the connection test shows: is the Primary filter picking the right mails? */
    data class TestResult(
        val inboxTotal: Int,
        val sampled: Int,
        val primaryInSample: Int,
        val latestPrimary: List<String>,
        val latestOther: List<String>,
    )

    /**
     * Result of one check. [baselined] = there was no cursor yet (or the mailbox was
     * rebuilt), so the current end of the inbox was recorded and nothing was fetched.
     * [read] = X-GM-MSGID → read in Gmail, for the already-kept mails that are still in the
     * inbox. [gone] = the already-kept mails that left the inbox (archived, deleted, moved to
     * spam — IMAP can't tell these apart). Both are empty when the lookup failed.
     */
    data class CheckResult(
        val uidValidity: Long,
        val lastUid: Long,
        val messages: List<MailMessage>,
        val baselined: Boolean,
        val scanned: Int,
        val read: Map<Long, Boolean> = emptyMap(),
        val gone: Set<Long> = emptySet(),
    )

    /** Where the already-kept mails stand: read state of those still in the inbox, and those that left. */
    data class Presence(val read: Map<Long, Boolean>, val gone: Set<Long>) {
        companion object {
            val NONE = Presence(emptyMap(), emptySet())

            /**
             * [asked] = the kept mails looked up; [found] = (X-GM-MSGID, read) of every inbox
             * search hit, the id null when it didn't come back. A mail counts as gone only when
             * every hit was identified — an unidentified hit could be any of them, so that
             * round drops nothing (a mail wrongly dropped would not come back).
             */
            fun of(asked: Collection<Long>, found: List<Pair<Long?, Boolean>>): Presence {
                val wanted = asked.toHashSet()
                if (wanted.isEmpty()) return NONE
                val read = HashMap<Long, Boolean>()
                var unidentified = false
                for ((id, seen) in found) {
                    if (id == null) unidentified = true else if (id in wanted) read[id] = seen
                }
                return Presence(read, if (unidentified) emptySet() else wanted - read.keys)
            }
        }
    }

    fun test(sample: Int = 30): TestResult = withInbox { f ->
        val total = f.messageCount
        val msgs = latest(f, sample)
        val primary = primaryOf(f, msgs).mapTo(HashSet()) { it.messageNumber }
        f.fetch(msgs, FetchProfile().apply { add(FetchProfile.Item.ENVELOPE) })
        val newestFirst = msgs.reversed()
        TestResult(
            inboxTotal = total,
            sampled = msgs.size,
            primaryInSample = primary.size,
            latestPrimary = newestFirst.filter { it.messageNumber in primary }.take(3).map { subjectOf(it) },
            latestOther = newestFirst.filter { it.messageNumber !in primary }.take(3).map { subjectOf(it) },
        )
    }

    /**
     * New Primary mail since [lastUid]; at most [max] of the newest are downloaded. Also
     * looks up, in the same session, whether the already-kept mails [known] (X-GM-MSGIDs)
     * have been read in Gmail since, or have left the inbox.
     */
    fun fetchNew(
        uidValidity: Long,
        lastUid: Long,
        known: Collection<Long> = emptyList(),
        max: Int = MessageStore.KEEP,
    ): CheckResult = withInbox { f ->
        val validity = f.uidValidity
        val top = highestUid(f)
        val result = when {
            lastUid < 0 || validity != uidValidity ->
                CheckResult(validity, top, emptyList(), baselined = true, scanned = 0)
            top <= lastUid ->
                CheckResult(validity, lastUid, emptyList(), baselined = false, scanned = 0)
            else -> {
                // "UID n:*" returns the last message even when nothing is above n — filter again.
                val range = f.getMessagesByUID(lastUid + 1, UIDFolder.MAXUID).filter { f.getUID(it) > lastUid }
                val newTop = maxOf(lastUid, range.maxOfOrNull { f.getUID(it) } ?: lastUid)
                val picked = primaryOf(f, range.toTypedArray()).sortedBy { f.getUID(it) }.takeLast(max)
                CheckResult(validity, newTop, download(f, picked), baselined = false, scanned = range.size)
            }
        }
        // Last, and allowed to fail on its own: new mail must never wait on the kept mails.
        // A failed lookup changes nothing (in particular, removes nothing).
        val presence = try {
            presenceOf(f, known)
        } catch (e: Exception) {
            Log.w(TAG, "kept-mail lookup failed: ${e.javaClass.simpleName}")
            Presence.NONE
        }
        result.copy(read = presence.read, gone = presence.gone)
    }

    /** Test helper: the newest [n] Primary mails, whether new or not. */
    fun fetchLatestPrimary(n: Int, sample: Int = 50): List<MailMessage> = withInbox { f ->
        val picked = primaryOf(f, latest(f, sample)).sortedBy { it.messageNumber }.takeLast(n)
        download(f, picked)
    }

    // ---------------------------------------------------------------------------

    private fun <T> withInbox(block: (GmailFolder) -> T): T {
        val store = GmailSSLStore(Session.getInstance(sessionProps()), null)
        store.connect(HOST, PORT, email, password)
        try {
            val f = store.getFolder("INBOX") as GmailFolder
            f.open(Folder.READ_ONLY)
            try {
                return block(f)
            } finally {
                try {
                    f.close(false)
                } catch (_: Exception) {
                }
            }
        } finally {
            try {
                store.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun sessionProps() = Properties().apply {
        // The Gmail store reads "mail.gimaps.*"; set the plain IMAPS names as well.
        for (p in listOf("mail.gimaps", "mail.imaps")) {
            put("$p.ssl.enable", "true")
            put("$p.ssl.checkserveridentity", "true")
            put("$p.connectiontimeout", CONNECT_TIMEOUT_MS)
            put("$p.timeout", IO_TIMEOUT_MS)
            put("$p.peek", "true")
        }
        put("mail.mime.address.strict", "false")
        put("mail.mime.decodefilename", "true")
    }

    private fun latest(f: GmailFolder, n: Int): Array<Message> {
        val total = f.messageCount
        return if (total <= 0) emptyArray() else f.getMessages(maxOf(1, total - n + 1), total)
    }

    /**
     * Read-in-Gmail state of the given mails and which of them left the inbox, in one
     * search + one flags fetch: `SEARCH OR X-GM-MSGID a OR X-GM-MSGID b …` then
     * `FETCH (FLAGS X-GM-MSGID)`. A mail the inbox search doesn't return has left the inbox.
     */
    private fun presenceOf(f: GmailFolder, msgIds: Collection<Long>): Presence {
        val ids = msgIds.distinct()
        if (ids.isEmpty()) return Presence.NONE
        val terms: List<SearchTerm> = ids.map { GmailMsgIdTerm(it) }
        val term = if (terms.size == 1) terms[0] else OrTerm(terms.toTypedArray())
        val found = f.search(term)
        if (found.isNotEmpty()) {
            f.fetch(found, FetchProfile().apply {
                add(FetchProfile.Item.FLAGS)
                add(GmailFolder.FetchProfileItem.MSGID)
            })
        }
        // getMsgId() answers -1 when the server didn't send the X-GM-MSGID.
        return Presence.of(ids, found.map { m ->
            (m as GmailMessage).msgId.takeIf { it != -1L } to m.isSet(Flags.Flag.SEEN)
        })
    }

    private fun primaryOf(f: GmailFolder, msgs: Array<Message>): List<Message> =
        if (msgs.isEmpty()) emptyList() else f.search(GmailRawSearchTerm(PRIMARY_QUERY), msgs).toList()

    /** UIDNEXT − 1 when the server reports it, else the UID of the last message (0 if empty). */
    private fun highestUid(f: GmailFolder): Long {
        val next = f.uidNext
        if (next > 0) return next - 1
        val total = f.messageCount
        return if (total <= 0) 0 else f.getUID(f.getMessage(total))
    }

    private fun download(f: GmailFolder, msgs: List<Message>): List<MailMessage> {
        if (msgs.isEmpty()) return emptyList()
        val arr = msgs.toTypedArray()
        f.fetch(arr, FetchProfile().apply {
            add(FetchProfile.Item.ENVELOPE)
            add(FetchProfile.Item.CONTENT_INFO)
            add(FetchProfile.Item.FLAGS)
            add(UIDFolder.FetchProfileItem.UID)
            add(GmailFolder.FetchProfileItem.MSGID)
        })
        return arr.mapNotNull { m ->
            try {
                // Flags were fetched before the body: reading the body with PEEK leaves \Seen alone.
                val read = m.isSet(Flags.Flag.SEEN)
                MailParser.parse(m as GmailMessage, email).copy(read = read)
            } catch (_: Exception) {
                null // one unreadable mail must not block the others
            }
        }
    }

    private fun subjectOf(m: Message): String =
        (try {
            m.subject
        } catch (_: Exception) {
            null
        })?.trim()?.ifEmpty { null } ?: "(no subject)"
}
