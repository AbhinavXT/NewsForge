package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.data.net.NseJson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate

class IndexWeightsRepositoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val rows = NseJson.rows(javaClass.classLoader!!.getResourceAsStream("nse/indices-data.json")!!.readBytes())
    private val day = 86_400_000L
    private val first = LocalDate.parse("2026-12-28")
    // Noon in India.
    private var now = first.toEpochDay() * day + 23_400_000L
    private var answer: List<Map<String, String?>>? = rows
    private var asked = 0

    private fun repository(minStocks: Int = 3) =
        IndexWeightsRepository({ asked++; answer }, folder.root, { now }, minStocks)

    @Test
    fun oneRequestADayKeptOnDisk() = runBlocking {
        val read = repository().nifty50()!!
        assertEquals(first, read.asOf)
        assertEquals(1.0, read.weights.values.sum(), 1e-9)
        assertEquals(read, repository().nifty50())
        assertEquals(1, asked)
        now += day
        assertEquals(first.plusDays(1), repository().nifty50()!!.asOf)
        assertEquals(2, asked)
    }

    @Test
    fun aFailedReadGivesTheLastWeightsWithTheirDateAndIsNotRepeatedThatDay() = runBlocking {
        val read = repository().nifty50()!!
        answer = null
        now += day
        val repository = repository()
        assertEquals(read, repository.nifty50())
        assertEquals(read, repository.nifty50())
        assertEquals(read, repository().nifty50())
        assertEquals(2, asked)
    }

    @Test
    fun weightsOlderThanThirtyDaysAreNotShown() = runBlocking {
        repository().nifty50()
        answer = null
        now += 30 * day
        assertEquals(first, repository().nifty50()!!.asOf)
        now += day
        assertNull(repository().nifty50())
    }

    @Test
    fun aThrownReadCountsAsTheDaysRequest() = runBlocking {
        val repository = IndexWeightsRepository({ asked++; error("refused") }, folder.root, { now }, 3)
        assertNull(repository.nifty50())
        assertNull(repository.nifty50())
        assertEquals(1, asked)
    }

    @Test
    fun aPartOfTheIndexIsNotKept() = runBlocking {
        assertNull(repository(minStocks = 45).nifty50())
    }
}
