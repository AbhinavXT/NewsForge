package com.abhinavxt.newsforge.data

import android.content.Context
import com.abhinavxt.newsforge.core.quote.BarSource
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.LongHistory
import com.abhinavxt.newsforge.core.quote.NseHistory
import com.abhinavxt.newsforge.core.quote.askedRecently
import com.abhinavxt.newsforge.core.quote.historyCurrent
import com.abhinavxt.newsforge.core.quote.replacesHistory
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.ScanDigest
import com.abhinavxt.newsforge.core.strategy.Flip
import com.abhinavxt.newsforge.core.strategy.Watched
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

/** A long history and where it came from. */
class LongBars(val bars: List<Candle>, val source: BarSource)

/** Five years of prices for backtests, and the strategies whose changes of mind the reader wants to hear about. */
class StrategyRepository(
    context: Context,
    private val market: MarketDataRepository,
    private val candles: CandleRepository,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Daily bars from the reader's broker, in one request where NSE needs twenty; null without one. */
    private val broker: suspend (symbol: String, days: Int) -> List<Candle>? = { _, _ -> null },
    /** Daily bars from NSE, when the broker has none to give. */
    private val exchange: suspend (symbol: String, bars: Int) -> List<Candle>? = { symbol, bars -> market.history(symbol, bars) },
) {
    private val folder = File(context.cacheDir, "long_history")
    private val prefs = context.applicationContext.getSharedPreferences("strategies", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(Watched.decode(prefs.getString(KEY_WATCHED, null)))
    val watched: StateFlow<List<Watched>> = state.asStateFlow()

    /** Up to five years of finished sessions. Twenty requests to NSE the first time, then one a day at most. */
    suspend fun longBars(symbol: String, upTo: Long? = null): List<Candle> = longHistory(symbol, upTo).bars

    /** [longBars], saying where they came from. */
    suspend fun longHistory(symbol: String, upTo: Long? = null): LongBars = withContext(Dispatchers.IO) {
        val key = key(symbol)
        val file = File(folder, "$key.csv")
        // A stored history that already reaches the session asked for is enough, however old the file.
        if (upTo != null) stored(symbol, upTo)?.let { return@withContext LongBars(it, source(file)) }
        val held = held(file)
        val heldSource = if (held.isEmpty()) BarSource.UNKNOWN else source(file)
        fun kept(bars: List<Candle>) = LongBars(finished(bars), heldSource)
        // By the last bar, not the file's age: the exchange may not have published today's yet.
        if (held.isNotEmpty() && historyCurrent(held.last().openTimeMillis, file.lastModified(), clock())) return@withContext kept(held)
        // An answer that was not kept leaves the file old, so without this every call would ask again.
        if (held.isNotEmpty() && askedRecently(askedAt[key] ?: 0L, clock(), ASK_GAP_MS)) return@withContext kept(held)
        val today = java.time.Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE).toLocalDate()
        // A stored history is only topped up: the days since its last bar, and read whole again if it was restated.
        var whole: BarSource? = null
        var topUp: BarSource? = null
        val fresh = finished(
            LongHistory.refreshed(held, today) { days ->
                val sent = broker(key, days ?: BROKER_DAYS)
                val from = if (sent != null) BarSource.ZERODHA else BarSource.NSE
                if (days == null) whole = from else topUp = from
                if (sent != null) LongHistory.Read(sent, BROKER_DAYS.toLong())
                else LongHistory.Read(exchange(key, if (days == null) LONG_BARS else TOP_UP_BARS).orEmpty(), NSE_SPAN_DAYS)
            },
        )
        askedAt[key] = clock()
        // A caller asking for a session is owed downloaded history or nothing, not the chart's bars.
        if (!replacesHistory(held, fresh)) return@withContext kept(held.ifEmpty { if (upTo == null) candles.dailyBars(key) else emptyList() })
        // A top-up from another source than the bars it was added to leaves some of each.
        val source = whole ?: heldSource.takeIf { it == topUp } ?: BarSource.UNKNOWN
        folder.mkdirs()
        runCatching { file.writeText("$SOURCE_LINE${source.name}\n${encode(fresh)}") }
        LongBars(fresh, source)
    }

    /** The stored history when it reaches the session [upTo] (epoch day); asks nothing of anyone. */
    fun stored(symbol: String, upTo: Long): List<Candle>? =
        finished(held(File(folder, "${key(symbol)}.csv"))).takeIf { bars -> bars.lastOrNull()?.let { ScanDigest.dayOf(it.openTimeMillis) >= upTo } == true }

    private fun key(symbol: String) = symbol.trim().uppercase().filter { it.isLetterOrDigit() || it in "&-" }

    /** What the file holds, less a last bar that was still forming when it was written. */
    private fun held(file: File) = if (!file.exists()) emptyList() else
        runCatching { decode(file.readText()).filter { MarketClock.isFinalDaily(it.openTimeMillis, file.lastModified()) } }.getOrDefault(emptyList())

    /** From the file's first line, which [decode] passes over; files written before it have none. */
    private fun source(file: File): BarSource {
        val first = runCatching { file.useLines { it.firstOrNull() } }.getOrNull()
        return BarSource.entries.firstOrNull { first == SOURCE_LINE + it.name } ?: BarSource.UNKNOWN
    }

    private val askedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Without a day's bar until it is final: a strategy decides at the close, not in the middle of the day. */
    fun finished(bars: List<Candle>): List<Candle> = bars.dropLastWhile { !MarketClock.isFinalDaily(it.openTimeMillis, clock()) }

    fun toggle(w: Watched) {
        val next = if (w in state.value) state.value - w else (state.value + w).takeLast(MAX_WATCHED)
        state.value = next
        prefs.edit().putString(KEY_WATCHED, Watched.encode(next)).apply()
    }

    var lastDay: Long
        get() = prefs.getLong(KEY_DAY, -1L)
        set(value) = prefs.edit().putLong(KEY_DAY, value).apply()

    /** [symbol]'s [bars] changed scale: where each strategy stood at [lastDay]'s close is worked out again, so that only a later session flips it. */
    fun rebase(symbol: String, bars: List<Candle>) {
        val states = Flip.decode(prefs.getString(KEY_STATES, null))
        val judged = finished(bars).filter { com.abhinavxt.newsforge.core.scan.ScanDigest.dayOf(it.openTimeMillis) <= lastDay }
        prefs.edit().putString(KEY_STATES, Flip.encode(Flip.rebased(states, state.value, symbol, judged))).apply()
    }

    /** What changed since the last check, on bars that end at a finished session; remembers the new state. */
    fun flips(series: Map<String, List<Candle>>): List<Flip> {
        val before = Flip.decode(prefs.getString(KEY_STATES, null))
        val (now, flips) = Flip.check(state.value, series.mapValues { finished(it.value) }, before)
        prefs.edit().putString(KEY_STATES, Flip.encode(now)).apply()
        return flips
    }

    internal companion object {
        fun encode(bars: List<Candle>) = bars.joinToString("\n") { "${it.openTimeMillis},${it.open},${it.high},${it.low},${it.close},${it.volume}" }

        fun decode(text: String) = text.lineSequence().mapNotNull { line ->
            val f = line.split(',').mapNotNull(String::toDoubleOrNull)
            if (f.size == 6) Candle(f[0].toLong(), f[1], f[2], f[3], f[4], f[5]) else null
        }.toList()

        const val SOURCE_LINE = "#source="
        const val LONG_BARS = 1_250
        const val ASK_GAP_MS = 30L * 60 * 1000
        const val MAX_WATCHED = 5
        const val KEY_WATCHED = "watched"
        const val KEY_STATES = "states"
        /** Five years; Zerodha sends at most 2,000 days at once. */
        const val BROKER_DAYS = 1_826
        /** Few enough bars for NSE's history to answer with one request. */
        const val TOP_UP_BARS = 10
        /** How far back the whole history from NSE goes. */
        const val NSE_SPAN_DAYS = NseHistory.MAX_WINDOWS * (NseHistory.WINDOW_DAYS + 1) - 1
        const val KEY_DAY = "last_day"
    }
}

