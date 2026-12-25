package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.data.net.FeedFetcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class QuoteRepositoryTest {

    private val minute = 60_000L
    private var now = 100 * minute
    private var exchange = nse(0, 0.0)
    private val repository = QuoteRepository(
        FeedFetcher(FeedFetcher.defaultClient()),
        clock = { now },
        symbolSource = { exchange },
    )

    private fun broker(at: Long, price: Double) = DeskPayload("BEL", DeskPayload.KIND_QUOTE, at, ltp = price)

    private fun nse(at: Long, price: Double, known: Boolean = true) =
        DeskPayload("BEL", DeskPayload.KIND_EXCHANGE, at, ltp = price, timeKnown = known)

    private fun afterExchange(quote: DeskPayload): Double? = runBlocking {
        exchange = quote
        repository.refreshLive(listOf("BEL"), minGapMillis = 0)
        repository.quotes().value.getValue("BEL").ltp
    }

    @Test
    fun `a delayed exchange quote does not replace a newer Zerodha one`() {
        repository.accept(listOf(broker(now, 401.0)))
        assertEquals(401.0, afterExchange(nse(now - minute, 399.0)))
        assertEquals(402.0, afterExchange(nse(now + minute, 402.0)))
    }

    @Test
    fun `without a trade time Zerodha stands only while fresh`() {
        repository.accept(listOf(broker(now, 401.0)))
        assertEquals(401.0, afterExchange(nse(now, 399.0, known = false)))
        now += 6 * minute
        assertEquals(399.0, afterExchange(nse(now, 399.0, known = false)))
    }

    @Test
    fun `a Zerodha quote from an earlier day does not block the exchange`() {
        repository.accept(listOf(broker(now - 90 * minute, 380.0)))
        assertEquals(399.0, afterExchange(nse(now - minute, 399.0)))
    }
}
