package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.work.tolerate

/** Broker first, the exchange for the rest; results are filed in [QuoteRepository]. */
suspend fun askLiveQuotes(app: AppContainer, symbols: List<String>) {
    val priced = tolerate("QuoteSync", "broker quotes") {
        if (!app.kiteRepository.checkLogin()) return@tolerate emptySet()
        val quotes = app.kiteRepository.liveQuotes(symbols, app.candleRepository::averageDailyVolume)
        app.quoteRepository.file(quotes)
        quotes.mapTo(HashSet()) { it.symbol }
    }.orEmpty()
    app.quoteRepository.refreshLive(symbols.filter { it !in priced })
}
