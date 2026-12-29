package com.abhinavxt.newsforge.ui.desk

import com.abhinavxt.newsforge.core.desk.DeskSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskScheduleSectionTest {

    private fun at(id: String, hour: Int, on: Boolean = true) = DeskSchedule(id, "preopen", hour * 60, on)

    @Test fun `a draft is dropped only once the schedule is known to be gone`() {
        assertFalse(isGone("a", null))
        assertFalse(isGone("a", listOf(at("a", 9))))
        assertFalse(isGone(null, emptyList()))
        assertTrue(isGone("a", emptyList()))
    }

    @Test fun `commands lose their backticks`() {
        val said = monoCommands("`log` can change your data, so `it` cannot.")
        assertEquals("log can change your data, so it cannot.", said.text)
        assertEquals(listOf("log", "it"), said.spanStyles.map { said.text.substring(it.start, it.end) })
    }

    @Test fun `quiet hours are said once, naming the times unless they are all`() {
        val quiet = { minute: Int -> minute >= 22 * 60 || minute < 6 * 60 }
        assertNull(quietNote(listOf(at("a", 9), at("b", 23, on = false)), quiet))
        assertEquals("In your quiet hours: it goes to the log without a notification.", quietNote(listOf(at("a", 23)), quiet))
        assertEquals("In your quiet hours: they all go to the log without a notification.", quietNote(listOf(at("a", 23), at("b", 5)), quiet))
        assertEquals(
            "In your quiet hours: the runs at 05:00 and 23:00 go to the log without a notification.",
            quietNote(listOf(at("a", 23), at("b", 5), at("c", 9)), quiet),
        )
        assertEquals("In your quiet hours: the run at 23:00 goes to the log without a notification.", quietNote(listOf(at("a", 23), at("c", 9)), quiet))
    }
}
