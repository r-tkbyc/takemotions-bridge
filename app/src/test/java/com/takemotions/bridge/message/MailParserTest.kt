package com.takemotions.bridge.message

import jakarta.mail.Message
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import jakarta.mail.internet.MimeUtility
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Date
import java.util.Properties

/**
 * Builds real MIME bytes (the same encodings Gmail delivers) and checks what the glasses
 * would get. Each message is written out and parsed back, so the decoding path is the
 * real one, not the in-memory objects.
 */
class MailParserTest {

    private val session = Session.getInstance(Properties())

    private fun roundTrip(m: MimeMessage): MimeMessage {
        m.saveChanges()
        val out = ByteArrayOutputStream()
        m.writeTo(out)
        return MimeMessage(session, ByteArrayInputStream(out.toByteArray()))
    }

    private fun base(): MimeMessage = MimeMessage(session).apply {
        sentDate = Date(1_790_000_000_000L)
    }

    @Test
    fun japaneseIso2022jp() {
        val m = base().apply {
            setFrom(InternetAddress("yamada@example.com", "山田太郎", "ISO-2022-JP"))
            setRecipients(Message.RecipientType.TO, arrayOf(InternetAddress("me@gmail.com")))
            setRecipients(
                Message.RecipientType.CC,
                arrayOf(InternetAddress("sato@example.com", "佐藤花子", "ISO-2022-JP")),
            )
            setSubject("来週の打ち合わせの件", "ISO-2022-JP")
            setText("お疲れさまです。\r\n\r\n\r\n\r\n火曜の 14 時からでいかがでしょうか。   \r\n", "ISO-2022-JP")
        }
        val r = MailParser.parse(roundTrip(m), "gmail:1", "me@gmail.com")
        assertEquals("山田太郎", r.from.name)
        assertEquals("yamada@example.com", r.from.address)
        assertEquals("来週の打ち合わせの件", r.subject)
        assertEquals("me@gmail.com", r.to.single().address)
        assertEquals("佐藤花子", r.cc.single().name)
        // CRLF → LF, trailing spaces gone, at most one blank line in a row.
        assertEquals("お疲れさまです。\n\n火曜の 14 時からでいかがでしょうか。", r.body)
        assertEquals(1_790_000_000_000L, r.date)
        assertTrue(r.attachments.isEmpty())
    }

    @Test
    fun alternativePrefersPlainText() {
        val alt = MimeMultipart("alternative").apply {
            addBodyPart(MimeBodyPart().apply { setText("プレーンの本文", "UTF-8") })
            addBodyPart(MimeBodyPart().apply { setContent("<p>HTML の本文</p>", "text/html; charset=UTF-8") })
        }
        val m = base().apply {
            setFrom(InternetAddress("a@example.com"))
            subject = "alt"
            setContent(alt)
        }
        assertEquals("プレーンの本文", MailParser.parse(roundTrip(m), "gmail:2", "me@gmail.com").body)
    }

    @Test
    fun htmlOnlyBecomesReadableText() {
        val html = """
            <html><head><title>T</title><style>.x{color:red}</style></head><body>
            <div style="display: none">プレヘッダー(見えない)</div>
            <p>こんにちは、<b>TakeMotions</b> さん。</p>
            <p>一行目<br>二行目</p>
            <ul><li>りんご</li><li>みかん</li></ul>
            <table><tr><td>日時</td><td>11月15日</td></tr></table>
            <img src="https://track.example.com/p.gif">
            <p><a href="https://example.com/x">詳しくはこちら</a>&nbsp;</p>
            <script>alert(1)</script>
            </body></html>
        """.trimIndent()
        val m = base().apply {
            setFrom(InternetAddress("news@example.com"))
            subject = "html"
            setContent(html, "text/html; charset=UTF-8")
        }
        val body = MailParser.parse(roundTrip(m), "gmail:3", "me@gmail.com").body
        println("---- html → text ----\n$body\n---------------------")
        assertFalse(body.contains("プレヘッダー"))
        assertFalse(body.contains("color:red"))
        assertFalse(body.contains("alert"))
        assertFalse(body.contains("https://"))
        assertTrue(body.contains("こんにちは、TakeMotions さん。"))
        assertTrue(body.contains("一行目\n二行目"))
        assertTrue(body.contains("・りんご\n・みかん"))
        assertTrue(body.contains("日時 11月15日"))
        assertTrue(body.contains("詳しくはこちら"))
        assertFalse(body.contains("\n\n\n"))
    }

    @Test
    fun attachmentsAreNamesOnly() {
        val mixed = MimeMultipart("mixed").apply {
            addBodyPart(MimeBodyPart().apply { setText("資料を送ります。", "UTF-8") })
            addBodyPart(MimeBodyPart().apply {
                setContent(byteArrayOf(1, 2, 3), "application/pdf")
                fileName = MimeUtility.encodeText("企画書_v3.pdf", "UTF-8", "B")
                disposition = "attachment"
            })
            addBodyPart(MimeBodyPart().apply {
                setText("a,b\n1,2", "UTF-8")
                fileName = "data.csv"
                disposition = "attachment"
            })
        }
        val m = base().apply {
            setFrom(InternetAddress("sato@example.com"))
            subject = "添付"
            setContent(mixed)
        }
        val r = MailParser.parse(roundTrip(m), "gmail:4", "me@gmail.com")
        assertEquals("資料を送ります。", r.body)
        assertEquals(listOf("企画書_v3.pdf", "data.csv"), r.attachments)
    }

    @Test
    fun longBodyIsCut() {
        val m = base().apply {
            setFrom(InternetAddress("a@example.com"))
            subject = "long"
            setText("あ".repeat(MailParser.BODY_MAX_CHARS + 500), "UTF-8")
        }
        val body = MailParser.parse(roundTrip(m), "gmail:5", "me@gmail.com").body
        assertTrue(body.endsWith("(…)"))
        assertTrue(body.length <= MailParser.BODY_MAX_CHARS + 5)
    }

    @Test
    fun missingHeadersDoNotThrow() {
        val raw = "Subject: \r\n\r\nbody only\r\n".toByteArray()
        val r = MailParser.parse(MimeMessage(session, ByteArrayInputStream(raw)), "gmail:6", "me@gmail.com")
        assertEquals("", r.from.address)
        assertEquals("", r.subject)
        assertEquals("body only", r.body)
    }
}
