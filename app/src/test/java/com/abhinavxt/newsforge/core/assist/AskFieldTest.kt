package com.abhinavxt.newsforge.core.assist

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AskFieldTest {
    @Test
    fun `a suggestion only fills an empty field`() {
        assertEquals("How is the market?", AskField.suggestion("", "How is the market?"))
        assertEquals("why is BEL", AskField.suggestion("why is BEL", "How is the market?"))
        assertEquals(listOf("a"), AskField.offered("", listOf("a")))
        assertEquals(emptyList<String>(), AskField.offered("w", listOf("a")))
    }

    @Test
    fun `send takes what is in the field`() {
        assertEquals(AskField.Sent("", "why"), AskField.send("  why "))
        assertNull(AskField.send("   ").question)
    }

    @Test
    fun `a question that failed goes back only into an empty field`() {
        assertEquals("why", AskField.failed("", "why"))
        assertEquals("typed since", AskField.failed("typed since", "why"))
    }

    /** Each question costs the reader money, so the page may have one way to ask: the Send button. */
    @Test
    fun `nothing on the Ask page asks but Send`() {
        val screen = File("src/main/java/com/abhinavxt/newsforge/ui/ask/AskScreen.kt").readText()
        val calls = Regex("""vm(\.|::)ask\b""").findAll(screen).toList()
        assertEquals(1, calls.size)
        assertEquals("sent.question?.let(vm::ask)", screen.lineSequence().single { "vm::ask" in it }.trim())
    }
}
