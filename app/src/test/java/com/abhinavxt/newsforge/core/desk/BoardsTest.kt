package com.abhinavxt.newsforge.core.desk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the bridge-era board left stored on phones must stay out of the desk log and off the tape. */
class BoardsTest {

    @Test
    fun `an old board is machine data, never a quote`() {
        val flat = mapOf(DeskPayloads.VERSION_KEY to "1", "kind" to "board", "symbol" to "SBIN")
        assertTrue(DeskPayloads.isMachine(flat))
        assertNull(DeskPayloads.fromFlat(flat))
    }

    @Test
    fun `an old board request is recognised`() {
        assertTrue(Boards.isRetiredRequest(" /Board NF "))
        assertFalse(Boards.isRetiredRequest("/board"))
    }
}
