package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.data.net.FeedFetcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveQuoteCutOffTest {

    private val asked = ArrayList<String>()
    private var now = 1_000_000_000L

    private val quotes = QuoteRepository(
        fetcher = FeedFetcher(FeedFetcher.defaultClient()),
        clock = { now },
        symbolSource = { symbol ->
            asked += symbol
            if (symbol == "HUNG") awaitCancellation()
            DeskPayload(symbol = symbol, kind = DeskPayload.KIND_QUOTE, ltp = 10.0, timestampMillis = now)
        },
    )

    @Test
    fun whatArrivedIsKeptAndTheRestGoesFirstNextTime() = runBlocking {
        val wanted = listOf("AAA", "HUNG", "BBB")
        withTimeoutOrNull(200) { quotes.refreshLive(wanted) }
        assertEquals(10.0, quotes.quotes().value["AAA"]?.ltp)
        now += 2L * 60 * 1000
        asked.clear()
        withTimeoutOrNull(200) { quotes.refreshLive(wanted) }
        assertEquals("BBB", asked.first())
    }
}
