package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.desk.CompanyAnswers
import com.abhinavxt.newsforge.core.news.BrokerShown
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Every request is answered here; none leaves the machine. Headlines are made up. */
class WebHeadlinesTest {
    @get:Rule val folder = TemporaryFolder()

    private var now = Instant.parse("2026-12-29T05:30:00Z").toEpochMilli()

    /** What each search answers: headlines, or null for a refusal. */
    private var list: List<String>? = null
    private var targets: List<String>? = null
    private var asked = 0

    private val repository: ResearchRepository by lazy {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            asked++
            val answer = if ("target price" in chain.request().url.queryParameter("q").orEmpty()) targets else list
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (answer == null) 429 else 200).message("x")
                .body(feed(answer.orEmpty()).toResponseBody("application/rss+xml".toMediaType())).build()
        }.build()
        // Only search reads it, and it needs a Context that the JVM has none of.
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val directory = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, SymbolDirectory::class.java) as SymbolDirectory
        ResearchRepository(FeedFetcher(client), directory, folder.root) { now }
    }

    private fun feed(titles: List<String>): String {
        val date = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(now - 3_600_000).atOffset(ZoneOffset.UTC))
        return "<rss version=\"2.0\"><channel><title>News</title>" + titles.joinToString("") {
            "<item><title>$it</title><link>https://example.com/${it.hashCode()}</link><pubDate>$date</pubDate></item>"
        } + "</channel></rss>"
    }

    /** As the page and the Desk both work it out from the held copy. */
    private fun shown(): BrokerShown {
        val held = repository.webHeadlines.value["SBIN"]
        return BrokerShown.of(
            "SBIN", emptyList(), held?.news?.map { it.asVersion() }, held?.targets?.map { it.asVersion() },
            SeedSymbols.LEXICON, 1000.0, emptyList(), now,
        )
    }

    @Test
    fun `with the web list refused the card, the strip and the Desk give one range and say it is incomplete`() = runBlocking {
        targets = listOf("Citi raises SBI target to Rs 1,100", "Nomura cuts SBI target to Rs 900")
        repository.webNews("sbin", "State Bank of India")
        repository.targetNews("SBIN", "State Bank of India")
        val shown = shown()
        val line = shown.incompleteLine()!!
        // The strip draws the consensus and the line.
        assertEquals(listOf(900.0, 1100.0), shown.view.consensus!!.let { listOf(it.low, it.high) })
        assertTrue(shown.rangeLine()!!.startsWith("Targets ₹900 to ₹1,100"))
        val desk = CompanyAnswers.targets("SBIN", shown, null)
        assertTrue(desk, "from ₹900 to ₹1,100" in desk && line in desk.lines())

        list = listOf("SBI opens a branch")
        repository.webNews("SBIN", "State Bank of India")
        assertNull(shown().incompleteLine())
        assertEquals(shown.view.consensus!!.median, shown().view.consensus!!.median, 0.0)
    }

    @Test
    fun `a refused search keeps the held answer and a newer one replaces it`() = runBlocking {
        targets = listOf("Citi raises SBI target to Rs 1,100")
        list = listOf("SBI opens a branch")
        repository.targetNews("SBIN", null)
        repository.webNews("SBIN", null)
        val first = repository.webHeadlines.value
        repository.targetNews("SBIN", null)
        assertEquals("a held answer is not asked for again", 2, asked)

        now += 24 * 3_600_000L
        targets = null
        list = null
        assertEquals(1, repository.targetNews("SBIN", null)!!.size)
        assertEquals(1, repository.webNews("SBIN", null).size)
        assertEquals(first, repository.webHeadlines.value)

        targets = listOf("Citi cuts SBI target to Rs 900")
        repository.targetNews("SBIN", null)
        assertEquals(listOf("Citi cuts SBI target to Rs 900"), repository.webHeadlines.value.getValue("SBIN").targets!!.map { it.title })
    }

    @Test
    fun `an empty answer is an answer, a refusal is not`() = runBlocking {
        assertNull(repository.targetNews("SBIN", null))
        targets = emptyList()
        assertEquals(0, repository.targetNews("SBIN", null)!!.size)
    }
}
