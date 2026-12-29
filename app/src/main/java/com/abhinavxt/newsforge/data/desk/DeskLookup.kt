package com.abhinavxt.newsforge.data.desk

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.desk.DeskProblem
import com.abhinavxt.newsforge.core.desk.lastClose
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.tag.SymbolEntry
import com.abhinavxt.newsforge.data.askLiveQuotes
import com.abhinavxt.newsforge.di.AppContainer
import kotlinx.coroutines.flow.first
import java.time.Instant

/** [source] is "Zerodha", "NSE" or "last close"; [quote] is null for the last one. */
data class DeskPrice(val quote: DeskPayload?, val last: Double, val source: String, val atMillis: Long?)

/** What several commands look up the same way. */
class DeskLookup(private val app: AppContainer) {

    /** Exact ticker or exact alias; else [DeskProblem] with up to three suggestions. */
    suspend fun symbol(word: String?, usage: String): SymbolEntry {
        if (word.isNullOrBlank()) throw DeskProblem("Which stock? $usage")
        // A pinned or scheduled command may still name a share by its old symbol.
        val now = SymbolRenames.current(word.uppercase())
        if (now != word.uppercase()) return symbol(now, usage)
        val found = app.symbolDirectory.search(word, SEARCHED)
        exact(word, found)?.let { return it }
        val ticker = word.uppercase()
        if (ticker in mine()) return SymbolEntry(ticker, ticker)
        val near = found.ifEmpty { app.symbolDirectory.search(word.dropLast(1), SEARCHED) }.take(3)
        val meant = if (near.isEmpty()) "" else " Did you mean ${near.joinToString(", ") { it.symbol }}?"
        throw DeskProblem("No stock called \"$word\".$meant")
    }

    /** Newest price: broker first, then exchange, then last daily close. */
    suspend fun price(symbol: String): DeskPrice {
        val key = symbol.trim().uppercase()
        val now = System.currentTimeMillis()
        val open = MarketClock.phase(now) == MarketPhase.OPEN
        if (open) askLiveQuotes(app, listOf(key))
        // Outside the session, only a quote from the last one beats the stored close.
        val session = day(if (open) now else MarketClock.lastCloseMillis(now))
        val quote = app.quoteRepository.quotes().value[key]
        val last = quote?.ltp
        val at = quote?.timestampMillis
        if (last != null && at != null && day(at) >= session) {
            return DeskPrice(quote, last, if (quote.isDelayed) "NSE" else "Zerodha", at)
        }
        app.candleRepository.request(key, CandleInterval.DAY)
        val (close, closedAt) = lastClose(app.candleRepository.dailyBars(key, upToLastClose = true), now)
            ?: throw DeskProblem("No price for $key from Zerodha or NSE, and none kept on the phone.")
        return DeskPrice(null, close, "last close", closedAt)
    }

    /** Held, at Zerodha or typed in by hand. */
    suspend fun held(): Set<String> =
        app.repository.watchlistView().first().desk.keys + app.holdingsRepository.holdings.value.map { it.symbol.uppercase() }

    /** Followed by hand, held (Zerodha or typed). */
    suspend fun mine(): Set<String> {
        return app.repository.watchlistView().first().manual.keys + held()
    }

    private fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    companion object {
        /** Wide, so an exact alias is not crowded out by tickers that merely start the same. */
        private const val SEARCHED = 50

        /** Never a fuzzy match: `log buy BEL` must not land on BELRISE. */
        internal fun exact(word: String, found: List<SymbolEntry>): SymbolEntry? =
            found.firstOrNull { it.symbol.equals(word, ignoreCase = true) }
                ?: found.singleOrNull { e -> e.aliases.any { it.equals(word, ignoreCase = true) } }
    }
}
