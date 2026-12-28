package com.abhinavxt.newsforge.ui.investors

import com.abhinavxt.newsforge.core.research.QuarterHolders
import com.abhinavxt.newsforge.core.research.Shareholders
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class BigInvestorsTest {
    private val read = mapOf("AAA" to listOf(QuarterHolders("AAA", LocalDate.of(2026, 9, 30), emptyList())))

    @Test
    fun knownInvestorsAreNotListedUntilSomethingIsRead() {
        assertEquals(listOf("Sunita Rao"), investorsHeld(listOf("Sunita Rao"), emptyMap()).map { it.first.name })
        assertEquals(1 + Shareholders.KNOWN.size, investorsHeld(listOf("Sunita Rao"), read).size)
    }

    @Test
    fun theEstimateAllowsForFollowedNames() {
        assertTrue(scanEstimate(all = false, following = true).endsWith("A little longer for followed names."))
        assertTrue("followed" !in scanEstimate(all = true, following = false))
    }

    @Test
    fun aRunningScanIsPacedAndEndsOnTheLatest() = runBlocking {
        val book = MutableStateFlow(mapOf(0 to 0))
        val seen = mutableListOf<Int>()
        val watching = launch { book.paced(200) { true }.collect { seen += it.size } }
        delay(50)
        for (i in 1..5) {
            book.value = book.value + (i to i)
            delay(5)
        }
        delay(500)
        watching.cancel()
        assertEquals(listOf(1, 6), seen)
    }
}
