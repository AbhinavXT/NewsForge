package com.abhinavxt.newsforge.core.desk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskAskTest {
    @Test
    fun `a sentence is a question, as typed`() {
        assertEquals("why is BEL falling", deskQuestion("  why is BEL falling "))
        assertEquals("why is BEL falling", deskQuestion("/why is BEL falling"))
        assertEquals("why BEL?", deskQuestion("why BEL?"))
    }

    @Test
    fun `one word and a two-word typo are not`() {
        assertNull(deskQuestion("bel"))
        assertNull(deskQuestion("prcie BEL"))
        assertNull(deskCorrection("prcie BEL"))
        assertNull(deskQuestion(""))
    }

    @Test
    fun `a longer line near a command offers both`() {
        assertEquals("alret BEL > 410", deskQuestion("alret BEL > 410"))
        assertEquals("alert BEL > 410", deskCorrection("alret BEL > 410"))
        assertEquals("which stocks rose today", deskQuestion("which stocks rose today"))
        assertEquals("follow stocks rose today", deskCorrection("which stocks rose today"))
        assertNull(deskCorrection("why is BEL falling"))
    }

    @Test
    fun `ask is dropped, and takes a line that starts with a command word`() {
        assertEquals("find cheap bank stocks", deskQuestion("ask find cheap bank stocks"))
        assertEquals("news about defence", deskQuestion("Ask  news about defence"))
        assertEquals("BEL", deskQuestion("ask BEL"))
        assertNull(deskQuestion("ask"))
        assertNull(deskQuestion("ask   "))
    }

    @Test
    fun `commands and order words are never questions`() {
        for (line in listOf("buy BEL now", "sell BEL", "price BEL", "find cheap bank stocks", "news about defence", "batch supertrend held")) {
            assertNull(line, deskQuestion(line))
        }
    }

    @Test
    fun `an order word with marks on it is still refused`() {
        for (line in listOf("buy? 10 BEL", "Sell! BEL now", "(order) BEL please")) {
            assertTrue(line, DeskCommands.parse(line) is DeskLine.Refused)
            assertNull(line, deskQuestion(line))
        }
    }

    @Test
    fun `a question needs two words with letters`() {
        for (line in listOf("BEL ?", "BEL 410", "?? !!", "\uD83D\uDE80 \uD83D\uDE80 \uD83D\uDE80", "ask ??")) assertNull(line, deskQuestion(line))
        assertEquals("BEL kyon gira", deskQuestion("BEL kyon gira"))
    }

    @Test
    fun `only the answer to a typed line can be taken to Ask`() {
        fun row(id: String, title: String?) = DeskMessage(id, "Answer", title, "body", 1)
        assertEquals("why is BEL falling", askableLine(row(answerId("1"), "why is BEL falling")))
        assertNull(askableLine(row(answerId("1"), "price BEL")))
        assertNull(askableLine(row(questionId("1"), null)))
        assertNull(askableLine(row(DeskNotices.id("price#1"), "BEL crossed 410")))
    }

    @Test
    fun `each setup has its words`() {
        assertEquals(AskSetup.CLAUDE, AskSetup.of(claude = true, hasKey = true))
        assertEquals(AskSetup.GEMINI, AskSetup.of(claude = false, hasKey = true))
        assertEquals(AskSetup.NO_KEY, AskSetup.of(claude = true, hasKey = false))
        assertEquals(AskSetup.NO_KEY, AskSetup.of(claude = false, hasKey = false))
        assertEquals("Ask NewsForge", AskSetup.CLAUDE.button)
        assertEquals("Uses your own paid Claude key. Nothing is sent until you tap Send on the next page.", AskSetup.CLAUDE.note)
        assertEquals("Ask NewsForge", AskSetup.GEMINI.button)
        assertEquals("Uses your own Gemini key, with a daily limit. Nothing is sent until you tap Send on the next page.", AskSetup.GEMINI.note)
        assertEquals("Set up Ask NewsForge", AskSetup.NO_KEY.button)
        assertEquals("Needs your own Claude or Gemini key. Claude is paid by use.", AskSetup.NO_KEY.note)
    }

    @Test
    fun `unknown lines stay out of the recent ones`() {
        assertFalse(joinsRecent("why is BEL falling"))
        assertFalse(joinsRecent("prcie BEL"))
        assertTrue(joinsRecent("price BEL"))
        assertTrue(joinsRecent("buy BEL"))
    }
}
