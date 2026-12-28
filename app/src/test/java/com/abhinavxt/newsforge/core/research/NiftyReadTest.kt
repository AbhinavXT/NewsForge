package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class NiftyReadTest {
    private val monday = LocalDate.of(2026, 11, 2)
    private val tuesday = monday.plusDays(1)
    private fun closes(vararg days: LocalDate) = days.map { MarketClock.closeMillis(it) to 25_000.0 }

    @Test
    fun anEmptyAnswerKeepsWhatWasHeldAndStartsNoWait() {
        val held = NiftyRead(monday, closes(monday), 0)
        assertEquals(held, NiftyRead.after(held, emptyList(), tuesday, 100))
        assertEquals(true, held.due(tuesday, 100))
        assertNull(NiftyRead.after(null, emptyList(), tuesday, 100))
    }

    @Test
    fun anAnswerWithoutTheLastCloseIsAskedForAgainAfterAWait() {
        val read = NiftyRead.after(null, closes(monday), tuesday, 0)!!
        assertEquals(false, read.due(tuesday, NiftyRead.RETRY_MS - 1))
        assertEquals(true, read.due(tuesday, NiftyRead.RETRY_MS))
    }

    @Test
    fun aCompleteAnswerLastsTheSession() {
        val read = NiftyRead.after(null, closes(monday, tuesday), tuesday, 0)!!
        assertEquals(false, read.due(tuesday, 10 * NiftyRead.RETRY_MS))
        assertEquals(true, read.due(tuesday.plusDays(1), 1))
    }
}
