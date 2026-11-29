package com.takemotions.bridge.message

import com.takemotions.bridge.message.GmailClient.Presence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which kept mails are still in the inbox (and read?), and which left it (archived / deleted). */
class PresenceTest {

    @Test
    fun missingFromTheSearchHasLeftTheInbox() {
        val p = Presence.of(listOf(1L, 2L, 3L), listOf(1L to true, 3L to false))
        assertEquals(mapOf(1L to true, 3L to false), p.read)
        assertEquals(setOf(2L), p.gone)
    }

    @Test
    fun noHitsMeansAllLeft() {
        // e.g. the whole inbox was archived
        val p = Presence.of(listOf(1L, 2L), emptyList())
        assertTrue(p.read.isEmpty())
        assertEquals(setOf(1L, 2L), p.gone)
    }

    @Test
    fun anUnidentifiedHitDropsNothing() {
        // The hit could be any of the kept mails: removing one wrongly would lose it for good.
        val p = Presence.of(listOf(1L, 2L, 3L), listOf(1L to true, null to false))
        assertEquals(mapOf(1L to true), p.read)
        assertTrue(p.gone.isEmpty())
    }

    @Test
    fun hitsNotAskedForAreIgnored() {
        val p = Presence.of(listOf(1L), listOf(1L to false, 99L to true))
        assertEquals(mapOf(1L to false), p.read)
        assertTrue(p.gone.isEmpty())
    }

    @Test
    fun nothingAskedNothingChanges() {
        val p = Presence.of(emptyList(), listOf(1L to true))
        assertTrue(p.read.isEmpty())
        assertTrue(p.gone.isEmpty())
    }
}
