package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.net.NseFilingsClient
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZonedDateTime

/** Every request is answered here from the saved filings; none leaves the machine. */
class ResultsRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    private fun file(name: String) = javaClass.getResourceAsStream("/nse/$name")!!.readBytes()

    private val read = mutableListOf<String>()
    private var yearBeforeFails = false
    private var quarterFails = false
    private var today = ZonedDateTime.parse("2026-10-08T20:00:00+05:30[Asia/Kolkata]")
    private val dir by lazy { folder.newFolder() }

    private fun repository(): ResultsRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            var code = 200
            val body = when {
                "integrated-filing-results" in url -> file("results-list-tcs.json")
                url.endsWith("SEP_2026.xml") -> file("results-tcs-full.xml").also { if (quarterFails) code = 404 }
                url.endsWith("SEP_2025.xml") -> file("results-tcs-full-year-before.xml").also { if (yearBeforeFails) code = 404 }
                else -> ByteArray(0)
            }
            if ("integrated-filing-results" in url || url.endsWith(".xml")) read += url.substringAfterLast('/')
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        var now = 0L
        // A clock that leaps, so the gap between requests costs the test nothing.
        val nse = NseFilingsClient(FeedFetcher(client)) { 10_000L.let { now += it; now } }
        return ResultsRepository(nse, dir) { today.toInstant().toEpochMilli() }
    }

    @Test
    fun `reads the quarter and the year before once, and keeps them`() = runBlocking {
        val repository = repository()
        assertEquals(ResultsCheckOutcome.HELD, repository.check("tcs"))
        assertEquals(listOf(73188.0, 65799.0), repository.book.value.getValue("TCS").map { it.sales })
        read.clear()
        assertEquals(ResultsCheckOutcome.HELD, repository.check("TCS"))
        assertEquals("only the list", 1, read.size)

        val again = repository()
        again.load()
        assertEquals(repository.book.value, again.book.value)
    }

    @Test
    fun `a quarter not yet filed downloads nothing`() = runBlocking {
        today = today.plusMonths(3)
        assertEquals(ResultsCheckOutcome.NOT_YET, repository().check("TCS"))
        assertEquals(1, read.size)
    }

    @Test
    fun `a filing that did not come is asked for again`() = runBlocking {
        yearBeforeFails = true
        val repository = repository()
        assertEquals(ResultsCheckOutcome.FAILED, repository.check("TCS"))
        yearBeforeFails = false
        assertEquals(ResultsCheckOutcome.HELD, repository.check("TCS"))
        assertEquals(2, repository.book.value.getValue("TCS").size)
    }

    @Test
    fun `a filing that never comes is given up after three tries, restarts included`() = runBlocking {
        yearBeforeFails = true
        assertEquals(ResultsCheckOutcome.FAILED, repository().check("TCS"))
        assertEquals(ResultsCheckOutcome.FAILED, repository().check("TCS"))
        assertEquals(ResultsCheckOutcome.HELD, repository().check("TCS"))
        read.clear()
        val repository = repository()
        assertEquals(ResultsCheckOutcome.HELD, repository.check("TCS"))
        assertEquals("only the list", 1, read.size)
        assertEquals(listOf(73188.0), repository.book.value.getValue("TCS").map { it.sales })
    }

    @Test
    fun `this quarter's filing is tried again a day after three failures`() = runBlocking {
        quarterFails = true
        repeat(3) { repository().check("TCS") }
        quarterFails = false
        read.clear()
        today = today.plusHours(23)
        assertEquals(ResultsCheckOutcome.NOT_YET, repository().check("TCS"))
        assertEquals("only the list", 1, read.size)
        today = today.plusHours(1)
        assertEquals(ResultsCheckOutcome.HELD, repository().check("TCS"))
        assertEquals(2, repository().apply { load() }.book.value.getValue("TCS").size)
    }

    @Test
    fun `150 requests a day, 60 of them kept for busy hours, restarts included`() = runBlocking {
        today = today.plusMonths(3)
        val first = repository()
        repeat(90) { first.check("TCS") }
        val second = repository()
        assertEquals(ResultsCheckOutcome.FAILED, second.check("TCS"))
        repeat(60) { second.check("TCS", hourly = true) }
        assertEquals(ResultsCheckOutcome.FAILED, second.check("TCS", hourly = true))
        assertEquals(150, read.size)
        today = today.plusDays(1)
        assertEquals(ResultsCheckOutcome.NOT_YET, second.check("TCS"))
    }

    @Test
    fun `a line cut short is skipped`() = runBlocking {
        repository().check("TCS")
        dir.resolve("results.jsonl").appendText("{\"s\":\"TC")
        val again = repository()
        again.load()
        assertEquals(2, again.book.value.getValue("TCS").size)
    }

    @Test
    fun `after NSE fails the page does not ask again for an hour, restarts included`() = runBlocking {
        quarterFails = true
        val repository = repository()
        repository.ensure("TCS")
        quarterFails = false
        read.clear()
        today = today.plusMinutes(59)
        repository.ensure("TCS")
        repository().ensure("TCS")
        assertEquals(0, read.size)
        today = today.plusMinutes(1)
        repository.ensure("TCS")
        assertEquals(2, repository.book.value.getValue("TCS").size)
    }

    @Test
    fun `the page asks once and not at all for a held quarter`() = runBlocking {
        val repository = repository()
        repository.ensure("TCS")
        val first = read.size
        repository.ensure("TCS")
        repository().ensure("TCS")
        assertEquals(first, read.size)
    }
}
