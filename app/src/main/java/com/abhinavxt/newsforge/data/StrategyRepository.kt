package com.abhinavxt.newsforge.data

import android.content.Context
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.askedRecently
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
import java.time.Instant

/** Five years of prices for backtests, and the strategies whose changes of mind the reader wants to hear about. */
class StrategyRepository(
    context: Context,
    private val market: MarketDataRepository,
    private val candles: CandleRepository,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Daily bars from the reader's broker, in one request where NSE needs twenty; null without one. */
    private val broker: suspend (symbol: String, days: Int) -> List<Candle>? = { _, _ -> null },
) {
    private val folder = File(context.cacheDir, "long_history")
    private val prefs = context.applicationContext.getSharedPreferences("strategies", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(Watched.decode(prefs.getString(KEY_WATCHED, null)))
    val watched: StateFlow<List<Watched>> = state.asStateFlow()

    /** Up to five years of finished sessions. Read once a day per stock: it takes twenty requests to NSE. */
    suspend fun longBars(symbol: String, upTo: Long? = null): List<Candle> = withContext(Dispatchers.IO) {
        // A stored history that already reaches the session asked for is enough, however old the file.
        if (upTo != null) stored(symbol, upTo)?.let { return@withContext it }
        val key = key(symbol)
        val file = File(folder, "$key.csv")
        val held = held(file)
        if (held.isNotEmpty() && file.lastModified() >= MarketClock.lastCloseMillis(clock())) return@withContext finished(held)
        // An answer that was not kept leaves the file old, so without this every call would ask again.
        if (held.isNotEmpty() && askedRecently(askedAt[key] ?: 0L, clock(), ASK_GAP_MS)) return@withContext finished(held)
        val fresh = broker(key, BROKER_DAYS) ?: market.history(key, LONG_BARS).orEmpty()
        askedAt[key] = clock()
        if (!replacesHistory(held, fresh)) return@withContext finished(held.ifEmpty { candles.dailyBars(key) })
        folder.mkdirs()
        runCatching { file.writeText(encode(fresh)) }
        finished(fresh)
    }

    /** The stored history when it reaches the session [upTo] (epoch day); asks nothing of anyone. */
    fun stored(symbol: String, upTo: Long): List<Candle>? =
        finished(held(File(folder, "${key(symbol)}.csv"))).takeIf { bars -> bars.lastOrNull()?.let { ScanDigest.dayOf(it.openTimeMillis) >= upTo } == true }

    private fun key(symbol: String) = symbol.trim().uppercase().filter { it.isLetterOrDigit() || it in "&-" }

    private fun held(file: File) = if (file.exists()) runCatching { decode(file.readText()) }.getOrDefault(emptyList()) else emptyList()

    private val askedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Without today's bar until the close: a strategy decides at the close, not in the middle of the day. */
    fun finished(bars: List<Candle>): List<Candle> {
        val now = clock()
        val today = Instant.ofEpochMilli(now).atZone(MarketClock.ZONE)
        val open = today.toLocalTime() < MarketClock.CLOSE_TIME
        return if (open && bars.lastOrNull()?.let { Instant.ofEpochMilli(it.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate() } == today.toLocalDate()) bars.dropLast(1) else bars
    }

    fun toggle(w: Watched) {
        val next = if (w in state.value) state.value - w else (state.value + w).takeLast(MAX_WATCHED)
        state.value = next
        prefs.edit().putString(KEY_WATCHED, Watched.encode(next)).apply()
    }

    var lastDay: Long
        get() = prefs.getLong(KEY_DAY, -1L)
        set(value) = prefs.edit().putLong(KEY_DAY, value).apply()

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

        const val LONG_BARS = 1_250
        const val ASK_GAP_MS = 30L * 60 * 1000
        const val MAX_WATCHED = 5
        const val KEY_WATCHED = "watched"
        const val KEY_STATES = "states"
        /** Five years; Zerodha sends at most 2,000 days at once. */
        const val BROKER_DAYS = 1_826
        const val KEY_DAY = "last_day"
    }
}

