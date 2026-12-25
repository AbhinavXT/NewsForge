package com.abhinavxt.newsforge.core.plan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JournalRAtTest {

    private fun entry(long: Boolean, stop: Double) = JournalEntry(1, "BEL", "", long, 100.0, stop, 10, 0)

    @Test
    fun `R runs in the trade's direction and needs a stop`() {
        assertEquals(2.0, entry(true, 95.0).rAt(110.0)!!, 1e-9)
        assertEquals(-1.0, entry(false, 105.0).rAt(105.0)!!, 1e-9)
        assertNull(entry(true, 100.0).rAt(110.0))
    }
}
