package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.data.net.FeedFetcher
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InsiderBookTest {

    /** Every request is answered here, none leaves the machine; BEL's lists are block pages. */
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url.toString()
        val body = if ("symbol=BEL" in url) "<html>blocked</html>" else "[]"
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()

    @Test fun readingStockAfterStockWarmsTheSessionOnce() = runBlocking {
        val asked = mutableListOf<String>()
        val counting = OkHttpClient.Builder().addInterceptor { chain ->
            synchronized(asked) { asked += chain.request().url.encodedPath }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("[]".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val repository = MarketExtrasRepository(FeedFetcher(counting))
        repository.insiderBook(listOf("HAL"))
        repository.insiderBook(listOf("BEL"))
        // Two warm-up pages, a filing and a pledge list a stock, and one market-wide takeover list.
        assertEquals(2 + 2 * 2 + 1, asked.size)
    }

    @Test fun anUnreadableFilingListIsNotAnEmptyOne() = runBlocking {
        val book = MarketExtrasRepository(FeedFetcher(client), warn = {}).insiderBook(listOf("BEL", "HAL"))
        assertEquals(setOf("BEL"), book.unanswered)
        assertEquals(setOf("BEL"), book.pledgesUnanswered)
        assertEquals(0, book.trades.size)
        assertFalse(book.complete)
    }

    @Test fun aPageInPlaceOfADisclosureLeavesTheReadIncomplete() = runBlocking {
        val filings = """[{"symbol":"HAL","broadcastDateTime":"23-Dec-2026 19:42:57","xmlFileName":"https://x.test/d.xml"}]"""
        fun read(disclosure: String, status: Int = 200) = runBlocking {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val url = chain.request().url.toString()
                val body = if ("pit-gg" in url) filings else if (url.endsWith("d.xml")) disclosure else "[]"
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("OK")
                    .code(if (url.endsWith("d.xml")) status else 200)
                    .body(body.toResponseBody("application/json".toMediaType())).build()
            }.build()
            MarketExtrasRepository(FeedFetcher(client), warn = {}) { 1_798_100_000_000L }.insiderBook(listOf("HAL"))
        }
        assertFalse(read("<html>try later</html>").complete)
        assertTrue(read("<xbrli:xbrl></xbrli:xbrl>").complete)
        // Not found is an answer; a server error is not.
        assertTrue(read("", status = 404).complete)
        assertFalse(read("", status = 503).complete)
    }
}
