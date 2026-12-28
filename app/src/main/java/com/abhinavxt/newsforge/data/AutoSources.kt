package com.abhinavxt.newsforge.data

import android.content.Context
import com.abhinavxt.newsforge.core.auto.StockList
import com.abhinavxt.newsforge.core.desk.DeskNotice
import com.abhinavxt.newsforge.core.market.RelativeStrength
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.scan.ScanDigest
import kotlinx.coroutines.flow.first
import java.time.LocalDate

/** Where the auto trader's one saved string lives. */
interface AutoStore {
    /** Throws when what is saved cannot be read, which is not the same as nothing saved. */
    fun read(): String?

    /** One atomic write; null removes it. */
    fun write(text: String?)

    /** Keeps a copy of text that could not be understood, so nothing can write over the only one. */
    fun setAside(text: String)
}

class PrefsAutoStore(context: Context) : AutoStore {
    private val prefs = context.applicationContext.getSharedPreferences("auto_trader", Context.MODE_PRIVATE)

    override fun read(): String? = prefs.getString(STATE, null)

    override fun write(text: String?) {
        prefs.edit().run { if (text == null) remove(STATE) else putString(STATE, text) }.commit()
    }

    override fun setAside(text: String) {
        if (prefs.all.none { it.key.startsWith(DAMAGED) && it.value == text }) {
            prefs.edit().putString(DAMAGED + System.currentTimeMillis(), text).commit()
        }
    }

    private companion object {
        const val STATE = "state"
        const val DAMAGED = "damaged_"
    }
}

/** Everything the auto trader asks of the rest of the app. Prices only: nothing here can trade. */
interface AutoSources {
    /** Whether Zerodha is sending price history, which lets everything be read at once. */
    val hasHistory: Boolean

    /** Which of [symbols] are known to be trade-to-trade. */
    suspend fun tradeToTrade(symbols: Collection<String>): Set<String> = emptySet()

    /** The stocks on [list]; null when it could not be read, which is not the same as empty. */
    suspend fun symbols(list: StockList): List<String>?

    /** The daily bars held on the phone. */
    suspend fun bars(symbols: Collection<String>): Map<String, List<Candle>>

    /** Adds the finished session [day] to every stock of [index], from one request. */
    suspend fun indexSession(index: String, day: Long)

    /** Asks for one stock's latest bars, or all that are kept. Says when the newest that came opens; null when nothing answered. */
    suspend fun topUp(symbol: String, full: Boolean): Long?

    /** When the newest daily bar stored on the phone opens, however it got there. */
    suspend fun newestStored(symbol: String): Long?

    /** The Nifty's closes fetched now, never from memory; empty when NSE does not answer. */
    suspend fun niftyNow(): Map<LocalDate, Double>

    /** The stored five-year history when it already reaches [upTo]; asks nothing. */
    fun storedLong(symbol: String, upTo: Long): List<Candle>?

    suspend fun longBars(symbol: String, upTo: Long): List<Candle>

    suspend fun keep(symbol: String, bars: List<Candle>)

    suspend fun nifty(): Map<LocalDate, Double>

    /** Splits and bonuses from [from] on; null when NSE will not say. */
    suspend fun shareFactors(symbol: String, from: LocalDate): List<Pair<LocalDate, Double>>?

    /** The whole market's bonuses, splits, rights and demergers, for the days it covers; null when not known. */
    suspend fun priceEvents(): PriceEvents?

    suspend fun note(notices: List<DeskNotice>)

    /** Has the background learner run when it can. */
    fun startLearning()
}

class LiveAutoSources(
    private val news: NewsRepository,
    private val holdings: HoldingsRepository,
    private val market: MarketDataRepository,
    private val candles: CandleRepository,
    private val strategies: StrategyRepository,
    private val facts: FactsRepository,
    private val extras: MarketExtrasRepository,
    private val events: PriceEventRepository,
    private val desk: DeskRepository,
    private val hasKiteHistory: () -> Boolean,
    private val startLearning: () -> Unit,
    private val inBe: suspend (Collection<String>) -> Set<String>,
) : AutoSources {
    override val hasHistory: Boolean get() = hasKiteHistory()

    override suspend fun tradeToTrade(symbols: Collection<String>): Set<String> = inBe(symbols)

    override suspend fun symbols(list: StockList): List<String>? {
        // The index list comes back empty only when it could not be fetched and none is cached.
        list.index?.let { return market.members(it).takeIf { found -> found.isNotEmpty() } }
        return if (list == StockList.HELD) holdings.symbols().toList() else news.watchlistSymbols().keys.toList()
    }

    override suspend fun bars(symbols: Collection<String>): Map<String, List<Candle>> =
        candles.dailySeries(symbols, candles.keepMillis(com.abhinavxt.newsforge.core.quote.CandleInterval.DAY), finalOnly = true).first()

    override suspend fun indexSession(index: String, day: Long) {
        val quotes = market.indexQuotes(index).filter { q -> q.timestampMillis?.let(ScanDigest::dayOf) == day }
        if (quotes.isNotEmpty()) candles.addSession(quotes)
    }

    override suspend fun topUp(symbol: String, full: Boolean) = candles.topUp(symbol, full)

    override suspend fun newestStored(symbol: String) = candles.newestStored(symbol)

    override suspend fun niftyNow() = RelativeStrength.closes(market.indexYear("NIFTY 50"))

    override fun storedLong(symbol: String, upTo: Long) = strategies.stored(symbol, upTo)

    override suspend fun longBars(symbol: String, upTo: Long) = strategies.longBars(symbol, upTo)

    override suspend fun keep(symbol: String, bars: List<Candle>) = candles.keep(symbol, bars)

    override suspend fun nifty() = facts.nifty()

    override suspend fun shareFactors(symbol: String, from: LocalDate) = extras.shareEvents(symbol, from)?.factors

    override suspend fun priceEvents() = events.events()

    override suspend fun note(notices: List<DeskNotice>) {
        desk.add(notices)
    }

    override fun startLearning() = startLearning.invoke()
}
