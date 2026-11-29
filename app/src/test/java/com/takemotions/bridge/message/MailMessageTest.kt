package com.takemotions.bridge.message

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The X-GM-MSGID is read back out of the id to ask Gmail whether the mail was read. */
class MailMessageTest {

    @Test
    fun msgIdFromCurrentId() {
        assertEquals(1849386718376391234L, MailMessage.msgIdOf("gmail:someone@example.com:1849386718376391234"))
    }

    @Test
    fun msgIdAboveSignedRangeIsKeptAsUnsigned() {
        // Ids are written with Long.toUnsignedString; reading them back must round-trip.
        val big = "18446744073709551615" // 2^64 - 1
        assertEquals(big, java.lang.Long.toUnsignedString(MailMessage.msgIdOf("gmail:a@b.c:$big")!!))
    }

    @Test
    fun notAGmailId() {
        assertNull(MailMessage.msgIdOf("line:0123abcd"))
        assertNull(MailMessage.msgIdOf("gmail:a@b.c:dummy-1"))
        assertNull(MailMessage.msgIdOf("gmail:a@b.c:"))
    }
}
