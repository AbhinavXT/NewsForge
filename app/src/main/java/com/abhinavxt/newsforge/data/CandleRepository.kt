@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.abhinavxt.newsforge.data

import android.util.Log
import com.abhinavxt.newsforge.core.ta.BoardBars
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleBatch
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.quote.CorporateActions
import com.abhinavxt.newsforge.core.quote.NseHistory
import com.abhinavxt.newsforge.core.quote.NseSeries
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.data.db.CANDLE_LIMIT
import com.abhinavxt.newsforge.data.db.CandleDao
import com.abhinavxt.newsforge.data.db.CandleEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** A history as it came; [complete] is false when a part of what was asked for did not answer. */
class FetchedHistory(
    val bars: List<Candle>,
    val complete: Boolean,
    /** For each split or bonus taken out, by the first bar after it: whether the announced ratio sized it, or only the gap. */
    val sized: Map<Long, Boolean> = emptyMap(),
    /** To be called once all of [bars] are written down, and not before. */
    val stored: () -> Unit = {},
)

/**
 * Price history for one company at a time: the reader's broker when signed in, the
 * exchange otherwise. Bars are kept, so a company opened a second time draws at once.
 */
class CandleRepository(
    private val dao: CandleDao,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Daily bars from the exchange, for when the broker has none to give. */
    private val fallback: (suspend (symbol: String, bars: Int) -> List<Candle>?)? = null,
    /**
     * Today's intraday bars from the exchange's price line, for when the broker has none.
     * The bars carry no volume, so they never replace a bar that has some.
     */
    private val intradayFallback: (suspend (symbol: String, minutes: Int) -> List<Candle>?)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Bars from the reader's own broker for this many days back; null when it has none to give. Asked before everyone else. */
    private val broker: (suspend (symbol: String, interval: CandleInterval, days: Int) -> List<Candle>?)? = null,
    /** [fallback] for a long history, saying whether every part of it answered; without it, what comes is taken as all there is. */
    private val whole: (suspend (symbol: String, bars: Int) -> FetchedHistory)? = null,
    private val log: (String) -> Unit = { Log.i(TAG, it) },
    /** Where [warmed] is kept between processes, which often end between two syncs; null keeps it in memory only. */
    private val warmFile: File? = null,
    /** The market's ex-dates, to find a history that was scaled by the gap; null when there is no list. */
    private val events: suspend () -> PriceEvents? = { null },
    /** Told, after the write, of a stock whose held bars changed scale: what was judged on them is worked out again. */
    private val onRescaled: suspend (String) -> Unit = {},
) {
    /**
     * Per stock, 0 for never: when a warm-up last asked for it, so that one that gives nothing
     * does not stay at the head of the queue; when its first load last answered in full, however
     * little there was of it; when it last did not; and when its stored bars were looked through for
     * missing sessions, which is done once. [resized] is the newest ex-day bar whose gap-sized history has been
     * asked for again, [scaled] when bars changed scale with [onRescaled] still to be told, and [refused] how
     * many times in a row a mending was refused.
     */
    private data class Warm(val tried: Long = 0, val whole: Long = 0, val cut: Long = 0, val mended: Long = 0, val resized: Long = 0, val scaled: Long = 0, val refused: Long = 0) {
        val times get() = listOf(tried, whole, cut, mended, resized, scaled, refused)
    }

    /** First touched on [ioDispatcher]. */
    private val warmed by lazy { java.util.concurrent.ConcurrentHashMap(loadWarmed()) }

    private fun note(symbol: String, change: (Warm) -> Warm) {
        warmed.compute(symbol) { _, held -> change(held ?: Warm()) }
    }

    /** A time ahead of the clock, which has since been set back, counts as never. */
    private fun past(millis: Long) = millis in 1..clock()

    /** A missing or damaged file is an empty one. */
    private fun loadWarmed(): Map<String, Warm> = try {
        warmFile?.readLines().orEmpty().associate { line ->
            val words = line.split(' ')
            // Files written by older versions have three or four times a line.
            val t = words.dropLast(1).map { it.toLong() }
            fun at(i: Int) = t.getOrElse(i) { 0L }
            words.last() to Warm(at(0), at(1), at(2), at(3), at(4), at(5), at(6))
        }
    } catch (_: IOException) {
        emptyMap()
    } catch (_: RuntimeException) {
        emptyMap()
    }

    /** Written whole and renamed into place; stocks not asked for in [WARM_KEEP_MS] are dropped. */
    @Synchronized
    private fun saveWarmed() {
        val from = clock() - WARM_KEEP_MS
        // [Warm.resized] and [Warm.refused] are kept for good: they stop a stock being asked for again, or space the asking.
        warmed.values.removeIf { w -> w.resized == 0L && w.refused == 0L && w.times.none { past(it) && it >= from } }
        val file = warmFile ?: return
        try {
            val part = File(file.path + ".part")
            part.writeText(warmed.entries.joinToString("\n") { (symbol, w) -> "${w.times.joinToString(" ")} $symbol" })
            if (!part.renameTo(file)) part.delete()
        } catch (_: IOException) {
            // Held in memory all the same.
        }
    }

    private enum class Fetch { STORED, EMPTY, REFUSED }

    /** What the broker has sent in full since the app started; after that only the newest days are asked for. */
    private val brokerFilled = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * Each stock's daily bar that is not final yet. Shown by every ordinary read and never written
     * down, so what is stored as history can be trusted; lost with the process and fetched again.
     */
    private val forming = MutableStateFlow<Map<String, Candle>>(emptyMap())

    /** Tells [onRescaled] of every stock still owed it: after a write, and again should the process have ended first. */
    suspend fun rebasePending() = withContext(ioDispatcher) {
        for (symbol in warmed.filterValues { it.scaled != 0L }.keys.toList()) {
            try {
                withContext(kotlinx.coroutines.NonCancellable) { onRescaled(symbol) }
                note(symbol) { it.copy(scaled = 0) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log("rebase failed: ${e.javaClass.simpleName}")
            }
            saveWarmed()
        }
    }

    /**
     * Whether storing [bars] puts held closes on another scale: a run of [MIN_RESCALED] held sessions moving by one
     * ratio, more than two sources differ by. The newest [QUOTE_BUILT] held are left out: a bar made from a quote
     * is replaced by the official close, which can differ from it by more than that and is no change of scale.
     */
    private suspend fun moves(symbol: String, bars: List<Candle>): Boolean {
        if (bars.isEmpty()) return false
        val held = dao.observeSeries(symbol, CandleInterval.DAY.wireName, bars.minOf { it.openTimeMillis }, CANDLE_LIMIT).first()
            .dropLast(QUOTE_BUILT).associate { it.openTimeMillis to it.close }
        var run = 0
        var by = 1.0
        for (bar in bars.sortedBy { it.openTimeMillis }) {
            val was = held[bar.openTimeMillis]?.takeIf { it > 0 && bar.close > 0 } ?: continue
            fun near(to: Double) = kotlin.math.abs(bar.close - was * to) <= maxOf(bar.close * CLOSE_ROUNDING, CLOSE_TICK)
            run = when {
                near(1.0) -> 0
                run > 0 && near(by) -> run + 1
                else -> 1.also { by = bar.close / was }
            }
            if (run >= MIN_RESCALED) return true
        }
        return false
    }

    /**
     * Whether the app divided the bars before bar [at] of [line] by the overnight gap and not by the ratio that sized
     * the action: the open is the close before it to the last digit, and the bars before it are neither as a source
     * sends them nor the exchange's divided by any of [ratios]. A gap that came out whole, as 990 to 90 does, leaves
     * whole volumes, so those alone tell nothing; a broker's bars, restated by the ratio, are sized by it.
     */
    private fun byGap(line: List<Candle>, at: Int, ratios: List<Double> = emptyList()): Boolean {
        if (!CorporateActions.gapScaled(line, at) || kotlin.math.abs(line[at - 1].close / line[at].open - 1) >= 1e-9) return false
        val before = line.subList(maxOf(0, at - 20), at)
        return !CorporateActions.asSent(before) && ratios.none { CorporateActions.sizedBy(before, it) }
    }

    /**
     * What the bars before the ex-day bar [at] of [symbol]'s [line] are divided by if the listed ratio sized it:
     * that ratio, and that with each later listed one too. Empty without a ratio.
     */
    private fun ratios(symbol: String, line: List<Candle>, at: Int, list: PriceEvents?): List<Double> {
        if (list == null) return emptyList()
        val ex = dayOf(line[at].openTimeMillis)
        val ratio = CorporateActions.announced(list.between(symbol, dayOf(line[at - 1].openTimeMillis).plusDays(1), ex).orEmpty()) ?: return emptyList()
        val later = list.between(symbol, ex.plusDays(1), dayOf(line.last().openTimeMillis)).orEmpty()
            .groupBy { it.exDate }.values.mapNotNull { CorporateActions.announced(it) }
        return listOf(ratio, later.fold(ratio, Double::times)).distinct()
    }

    /** How many runs of [warm] are fetching. */
    val warming = MutableStateFlow(0)

    private fun isFinal(bar: Candle) = MarketClock.isFinalDaily(bar.openTimeMillis, clock())

    private fun dayOf(millis: Long) = java.time.Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    /** [bars] with [bar] as its day's bar, unless they already reach past it. */
    private fun withForming(bars: List<Candle>, bar: Candle?): List<Candle> {
        if (bar == null) return bars
        val day = dayOf(bar.openTimeMillis)
        if (bars.isNotEmpty() && dayOf(bars.last().openTimeMillis) > day) return bars
        return bars.filter { dayOf(it.openTimeMillis) < day } + bar
    }

    /** The newest bar held. An unfinished one counts only until its day is over, so that the final one is then fetched. */
    private suspend fun newest(symbol: String, interval: CandleInterval): Long? {
        val unfinished = forming.value[symbol]?.takeIf { interval == CandleInterval.DAY && !isFinal(it) }?.openTimeMillis
        return listOfNotNull(dao.newestOpenTime(symbol, interval.wireName), unfinished).maxOrNull()
    }

    private suspend fun fetchBroker(symbol: String, interval: CandleInterval, quiet: Boolean = false, full: Boolean = false): Long? {
        val source = broker ?: return null
        val key = "$symbol/${interval.wireName}"
        val newest = dao.newestOpenTime(symbol, interval.wireName)
        val all = (keepMillis(interval) / DAY_MS).toInt()
        val since = newest?.takeIf { !full && key in brokerFilled }
        val bars = source(symbol, interval, if (since != null) ((clock() - since) / DAY_MS).toInt() + 1 else all)
        if (bars.isNullOrEmpty()) return null
        val stored = if (since != null && interval == CandleInterval.DAY) unmixed(symbol, bars, since, quiet) { source(symbol, interval, all) } else bars
        storeBars(listOf(CandleBatch(symbol, interval, stored)), quiet)
        brokerFilled += key
        return bars.maxOf { it.openTimeMillis }
    }

    /** Stocks whose whole history was asked for again because the broker had restated it, since the app started. */
    private val restatedAsked = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * What to store of the top-up [fresh]. A finished session that now closes elsewhere means the
     * broker has restated the past for a bonus or split, so [whole] is asked for, once a run. Without
     * all of it only the sessions after [newest] are taken: restated bars beside older ones as traded
     * would show the event days before its ex-date.
     */
    private suspend fun unmixed(symbol: String, fresh: List<Candle>, newest: Long, quiet: Boolean, whole: suspend () -> List<Candle>?): List<Candle> {
        val held = dao.observeSeries(symbol, CandleInterval.DAY.wireName, clock() - DAILY_KEEP_MS, CANDLE_LIMIT).first()
        val closes = held.associate { it.openTimeMillis to it.close }
        val today = dayOf(clock())
        val restated = fresh.any { bar ->
            val before = closes[bar.openTimeMillis]
            before != null && dayOf(bar.openTimeMillis) < today && kotlin.math.abs(bar.close - before) > maxOf(before * CLOSE_ROUNDING, CLOSE_TICK)
        }
        if (!restated) return fresh
        val added = fresh.filter { it.openTimeMillis > newest }
        if (!restatedAsked.add(symbol)) return added
        // Stored first, so that a request cut off loses nothing.
        storeBars(listOf(CandleBatch(symbol, CandleInterval.DAY, added)), quiet)
        val again = try {
            whole().orEmpty()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // The same as no answer.
            emptyList()
        }
        val times = again.mapTo(HashSet()) { it.openTimeMillis }
        return if (closes.keys.all { it in times } && fresh.all { it.openTimeMillis in times }) again else added
    }

    /** Per symbol and size, when the exchange's line was last fetched. */
    private val intradayAskedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Per symbol, when an alert last asked for a missing daily bar. */
    private val dailyAskedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * The stored bars for one company and size, oldest first.
     *
     * Bounded by [CandleInterval] rather than by a single window: a year of daily bars is
     * the point of the daily chart, and a year of one-minute bars is several hundred
     * thousand rows nobody will scroll.
     *
     * @param windowMillis how far back to read. The full-screen chart asks for all that is
     *   kept; everyone else reads a few sessions of intraday bars.
     */
    fun series(
        symbol: String,
        interval: CandleInterval,
        windowMillis: Long = if (interval.isIntraday) INTRADAY_KEEP_MS else DAILY_KEEP_MS,
    ): Flow<List<Candle>> {
        val wanted = symbol.trim().uppercase()
        return ticks(WINDOW_TICK_MS, clock)
            .flatMapLatest { now ->
                dao.observeSeries(
                    symbol = wanted,
                    interval = interval.wireName,
                    since = now - windowMillis,
                    // The query reads oldest first, so a limit below the window drops today.
                    limit = if (interval.isIntraday) INTRADAY_LIMIT else CANDLE_LIMIT,
                )
            }
            .map { rows -> rows.map { it.toDomain() } }
            .let { stored ->
                if (interval != CandleInterval.DAY) stored
                else combine(stored, forming.map { it[wanted] }.distinctUntilChanged(), ::withForming)
            }
            .flowOn(Dispatchers.Default)
    }

    /**
     * Daily bars for one company now, fetching from [fallback] first when the phone holds
     * too few or they have gone stale. For research and ranking, which need an answer in
     * this call.
     *
     * @param upToLastClose also fetch when the last finished session is missing, at most
     *   once an hour per symbol: for alerts, which compare today with the session before.
     */
    suspend fun dailyBars(symbol: String, wanted: Int = 250, upToLastClose: Boolean = false): List<Candle> {
        val key = symbol.trim().uppercase()
        // Up to the last close means finished sessions only: alerts and strategies act on these.
        suspend fun read() = if (upToLastClose) dailySeries(listOf(key), DAILY_KEEP_MS, finalOnly = true).first()[key].orEmpty()
        else series(key, CandleInterval.DAY).first()
        val held = read()
        val oldest = if (upToLastClose) {
            MarketClock.lastCloseMillis(clock()) - DAY_MS
        } else {
            clock() - HISTORY_STALE_MS
        }
        fun enough(bars: List<Candle>) =
            bars.isNotEmpty() && bars.size >= wanted * 3 / 4 && bars.last().openTimeMillis >= oldest
        if (enough(held)) return held
        if (upToLastClose) {
            val now = clock()
            if (now - (dailyAskedAt[key] ?: 0L) < DAILY_ASK_GAP_MS) return held
            dailyAskedAt[key] = now
        }
        try {
            request(key, CandleInterval.DAY)
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Cut off is not asked: the next check must not take what is held for the answer.
            dailyAskedAt.remove(key)
            throw e
        }
        return read().ifEmpty { held }
    }

    /**
     * Up to two years of daily bars for a backtest: what the phone holds when it holds
     * [wanted] fresh ones, otherwise NSE's history read in full. Straight to NSE rather
     * than the broker, whose share of history is sized for charts.
     */
    suspend fun deepDailyBars(symbol: String, wanted: Int = DEEP_BARS): List<Candle> {
        val key = symbol.trim().uppercase()
        val held = series(key, CandleInterval.DAY).first()
        val fresh = held.isNotEmpty() && clock() - held.last().openTimeMillis <= HISTORY_STALE_MS
        if (held.size >= wanted * 9 / 10 && fresh) return held
        withContext(ioDispatcher) { fetchFallback(key, wanted) }
        return series(key, CandleInterval.DAY).first().ifEmpty { held }
    }

    /** Per symbol, when a test over many stocks last asked for its whole two years. */
    private val fullAskedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Stocks left short of two years because the history asked for did not all arrive. */
    private val cut = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Whether [testBars] gave less than there is of [symbol], for a read that failed part way. */
    fun cutShort(symbol: String): Boolean = symbol.trim().uppercase() in cut

    /**
     * Finished daily bars for a test over many stocks. The two years are asked for when the
     * phone holds less, and only the newest days after that; a short listing, which can never
     * hold them, is asked once a day. Not logged by name: the stocks may be ones the reader holds.
     */
    suspend fun testBars(symbol: String): List<Candle> = withContext(ioDispatcher) {
        val key = symbol.trim().uppercase()
        suspend fun read() = dailySeries(listOf(key), DAILY_KEEP_MS, finalOnly = true).first()[key].orEmpty()
        val held = read()
        val now = clock()
        if (held.size < DEEP_BARS * 9 / 10 && now - (fullAskedAt[key] ?: 0L) >= DAY_MS) {
            // A read that was cut off, or brought nothing, is tried again sooner than one that brought all there is.
            val answered = fetchWhole(key)
            fullAskedAt[key] = if (answered) now else now - DAY_MS + DAILY_ASK_GAP_MS
            if (!answered && read().size < DEEP_BARS * 9 / 10) cut += key else cut -= key
        } else if ((held.lastOrNull()?.openTimeMillis ?: 0L) < MarketClock.lastCloseMillis(now) - DAY_MS &&
            now - (dailyAskedAt[key] ?: 0L) >= DAILY_ASK_GAP_MS
        ) {
            dailyAskedAt[key] = now
            topUp(key)
        }
        // A top-up restates only the newest months after a split or bonus; this restates the rest.
        val bars = read()
        val list = if (CorporateActions.actions(bars).isEmpty()) null else events()
        CorporateActions.adjust(bars, listed = { from, to -> list?.between(key, from, to).orEmpty() })
    }

    /** Stores the two years a test wants, unlogged; true when nothing of them was left unasked or unanswered. */
    private suspend fun fetchWhole(symbol: String): Boolean {
        if (fetchBroker(symbol, CandleInterval.DAY, quiet = true, full = true) != null) return true
        val fetched = try {
            exchange(symbol, DEEP_BARS)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "fallback history failed: ${e.javaClass.simpleName}")
            return false
        }
        if (fetched.bars.isEmpty()) return false
        return storeExchange(symbol, fetched, deep = true, quiet = true) && fetched.complete
    }

    /**
     * The mean volume of the last [sessions] completed daily bars, or null without enough.
     * The yardstick for an exchange quote's relative volume.
     */
    suspend fun averageDailyVolume(symbol: String, sessions: Int = 20): Double? {
        val bars = series(symbol.trim().uppercase(), CandleInterval.DAY).first()
        val dayStart = java.time.Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE)
            .toLocalDate().atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli()
        val done = bars.filter { it.openTimeMillis < dayStart && it.volume > 0 }.takeLast(sessions)
        if (done.size < MIN_VOLUME_SESSIONS) return null
        return done.map { it.volume }.average()
    }

    /**
     * Asks for one stock's latest daily bars whatever is held, and says when the newest one that
     * came opens; null when nothing did.
     * Not logged by name: the stock may be one the reader holds.
     */
    suspend fun topUp(symbol: String, full: Boolean = false): Long? = withContext(ioDispatcher) {
        val wanted = symbol.trim().uppercase()
        fetchBroker(wanted, CandleInterval.DAY, quiet = true, full = full)?.let { return@withContext it }
        val newest = dao.newestOpenTime(wanted, CandleInterval.DAY.wireName)
        val bars = if (full || newest == null || clock() - newest > LONG_GAP_MS) defaultBars(CandleInterval.DAY) else TOP_UP_BARS
        val fetched = exchange(wanted, bars)
        if (fetched.bars.isEmpty()) return@withContext null
        if (!storeExchange(wanted, fetched, quiet = true)) return@withContext null
        fetched.bars.maxOf { it.openTimeMillis }
    }

    /** When the newest daily bar written down opens, by whichever version wrote it. */
    suspend fun newestStored(symbol: String): Long? = dao.newestOpenTime(symbol.trim().uppercase(), CandleInterval.DAY.wireName)

    /** Stores daily bars read elsewhere; those older than are kept are dropped. */
    suspend fun keep(symbol: String, bars: List<Candle>) {
        val from = clock() - DAILY_KEEP_MS
        var recent = bars.filter { it.openTimeMillis >= from }.sortedBy { it.openTimeMillis }
        if (recent.isEmpty()) return
        val wanted = symbol.trim().uppercase()
        val held = dao.observeSeries(wanted, CandleInterval.DAY.wireName, from, CANDLE_LIMIT).first().map { it.toDomain() }
        // An older file may be scaled by the gap where the held bars no longer are: it follows them.
        for (at in recent.lastIndex downTo 1) {
            if (!byGap(recent, at)) continue
            val ex = recent[at].openTimeMillis
            val h = held.indexOfFirst { it.openTimeMillis == ex }
            if (h <= 0 || byGap(held, h) || held[h - 1].openTimeMillis != recent[at - 1].openTimeMillis) continue
            recent = CorporateActions.scaled(recent, listOf(ex to recent[at - 1].close / held[h - 1].close))
        }
        storeBars(listOf(CandleBatch(wanted, CandleInterval.DAY, recent)), quiet = true)
    }

    private suspend fun storeBars(batches: List<CandleBatch>, quiet: Boolean = false) = withContext(ioDispatcher) {
        if (batches.isEmpty()) return@withContext
        var rescaled = false
        for (batch in batches) {
            var bars = batch.candles
            if (batch.interval == CandleInterval.DAY) {
                val (done, unfinished) = bars.partition(::isFinal)
                bars = done
                forming.update { held ->
                    val open = unfinished.maxByOrNull { it.openTimeMillis }
                    val last = done.maxOfOrNull { it.openTimeMillis }
                    when {
                        open != null -> held + (batch.symbol to open)
                        last != null && held[batch.symbol]?.let { dayOf(it.openTimeMillis) <= dayOf(last) } == true -> held - batch.symbol
                        else -> held
                    }
                }
                // Noted before the write, so that a process ended after it still tells.
                if (moves(batch.symbol, bars)) {
                    note(batch.symbol) { it.copy(scaled = clock()) }
                    saveWarmed()
                    rescaled = true
                }
            }
            dao.upsertAll(
                bars.map { candle ->
                    CandleEntity(
                        symbol = batch.symbol,
                        interval = batch.interval.wireName,
                        openTimeMillis = candle.openTimeMillis,
                        open = candle.open,
                        high = candle.high,
                        low = candle.low,
                        close = candle.close,
                        volume = candle.volume,
                    )
                }
            )
        }
        // Pruned on the write rather than on a timer, so the table cannot grow without
        // something having arrived to grow it.
        for (interval in CandleInterval.entries) {
            dao.pruneOlderThan(interval.wireName, clock() - keepMillis(interval))
        }
        if (rescaled) rebasePending()
        if (!quiet) log("candles: ${batches.size} series, ${batches.sumOf { it.candles.size }} bars")
    }

    /**
     * Fetches a history, unless one recent enough is already held. The broker is asked first;
     * upsert keeps the newest, still-forming bar current.
     *
     * The gap check is on the newest stored bar rather than on when the last request was
     * made, so an ask that brought nothing is not waited out. Upsert, not insert.
     */
    suspend fun request(
        symbol: String,
        interval: CandleInterval,
        bars: Int = defaultBars(interval),
    ): Unit = withContext(ioDispatcher) {
        val wanted = symbol.trim().uppercase()
        val newest = newest(wanted, interval)
        val held = dao.count(wanted, interval.wireName)
        val fresh = newest != null &&
            clock() - newest < staleAfterMillis(interval) &&
            held >= bars / 2
        if (fresh) {
            if (interval == CandleInterval.DAY) holed(wanted, events())?.let { mend(wanted, it) }
            return@withContext
        }
        if (fetchBroker(wanted, interval) != null) return@withContext
        if (interval == CandleInterval.DAY) fetchFallback(wanted, bars) else fetchIntradayFallback(wanted, interval)
    }

    /**
     * Today's bars from [intradayFallback], stored where no bar with volume already is.
     * At most once a minute per symbol and size: the line only gains a point a minute.
     */
    private suspend fun fetchIntradayFallback(symbol: String, interval: CandleInterval) {
        val source = intradayFallback ?: return
        val minutes = when (interval) {
            CandleInterval.FIVE_MINUTE -> 5
            CandleInterval.MINUTE -> 1
            CandleInterval.DAY -> return
        }
        val key = "$symbol/${interval.wireName}"
        val now = clock()
        if (now - (intradayAskedAt[key] ?: 0L) < INTRADAY_ASK_GAP_MS) return
        intradayAskedAt[key] = now
        val fetched = try {
            source(symbol, minutes)
        } catch (e: kotlinx.coroutines.CancellationException) {
            intradayAskedAt.remove(key)
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "exchange intraday failed: ${e.javaClass.simpleName}")
            null
        }
        if (fetched.isNullOrEmpty()) return
        val since = fetched.first().openTimeMillis
        val withVolume = dao.openTimesWithVolume(symbol, interval.wireName, since).toHashSet()
        val kept = fetched.filter { it.openTimeMillis !in withVolume }
        if (kept.isNotEmpty()) storeBars(listOf(CandleBatch(symbol, interval, kept)))
    }

    /** When [boardBars] last asked for each symbol; lost with the process, which costs one refetch. */
    private val boardFetchedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * The last few sessions of five-minute bars from the reader's broker, for the board: stored
     * as they arrive, so a later pass asks only from the newest day held, and not at all once
     * they have been asked for after the last close. Empty when a needed fetch brought nothing, so that old bars
     * are never read as today's.
     */
    suspend fun boardBars(symbol: String): List<Candle> {
        val key = symbol.trim().uppercase()
        // Bars without volume are the exchange's price line, not the broker's.
        suspend fun held() = series(key, CandleInterval.FIVE_MINUTE, BoardBars.WINDOW_DAYS * DAY_MS).first().filter { it.volume > 0 }
        val before = held()
        val asked = clock()
        val days = BoardBars.daysToFetch(before, asked, boardFetchedAt[key]) ?: return before
        val bars = broker?.invoke(key, CandleInterval.FIVE_MINUTE, days)
        if (bars.isNullOrEmpty()) return emptyList()
        storeBars(listOf(CandleBatch(key, CandleInterval.FIVE_MINUTE, bars)))
        boardFetchedAt[key] = asked
        return held()
    }

    /** Adds the session [quotes] describe to every stock whose history ends the day before it. */
    suspend fun addSession(quotes: List<com.abhinavxt.newsforge.core.desk.DeskPayload>) {
        // A quote from before the bell is not the session's close, however late it was fetched.
        val closing = quotes.filter { q -> q.timestampMillis?.let { it >= MarketClock.closeMillis(dayOf(it)) } == true }
        val newest = dailySeries(closing.map { it.symbol }, windowMillis = 14 * DAY_MS, finalOnly = true).first().mapValues { it.value.last() }
        storeBars(closing.mapNotNull { q ->
            val bar = newest[q.symbol]?.let { com.abhinavxt.newsforge.core.ta.ChartBars.nextSession(it, q) } ?: return@mapNotNull null
            CandleBatch(q.symbol, CandleInterval.DAY, listOf(bar))
        }, quiet = true)
    }

    /** Pulls a year of daily bars from the broker or [fallback] and stores them; quiet on failure. */
    private suspend fun fetchFallback(
        symbol: String, bars: Int, quiet: Boolean = false,
        /** To fill a hole: nothing is stored unless all of it came, and what is held and agrees stays as it is. */
        mending: Boolean = false,
    ): Fetch {
        if (fetchBroker(symbol, CandleInterval.DAY, quiet, full = mending) != null) return Fetch.STORED
        val first = dao.count(symbol, CandleInterval.DAY.wireName) == 0
        val fetched = try {
            exchange(symbol, bars)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "fallback history failed: ${e.javaClass.simpleName}")
            return Fetch.REFUSED
        }
        if (mending && !fetched.complete) return Fetch.REFUSED
        if (fetched.bars.isNotEmpty()) {
            if (!storeExchange(symbol, fetched, deep = mending || bars >= DEEP_BARS, quiet, mending)) return Fetch.REFUSED
            if (bars >= defaultBars(CandleInterval.DAY)) {
                note(symbol) { if (fetched.complete) it.copy(whole = clock(), cut = 0, mended = if (first) clock() else it.mended) else it.copy(cut = clock()) }
            }
        }
        return when {
            !fetched.complete -> Fetch.REFUSED
            fetched.bars.isEmpty() -> Fetch.EMPTY
            else -> Fetch.STORED
        }
    }

    private suspend fun exchange(symbol: String, bars: Int): FetchedHistory =
        whole?.invoke(symbol, bars) ?: FetchedHistory(fallback?.invoke(symbol, bars).orEmpty(), complete = true)

    /** Per stock, when all of its history was last asked of the exchange for the sake of one scale. */
    private val rescaledAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Stores the exchange's bars so that all that is held stays on one scale. Where they differ from those held as
     * by a split, one was found or withdrawn since, and older bars than came must follow: all of them are asked for,
     * unless [deep] says this is that. Where they differ by less, over more than a session, the held ones are the
     * broker's, who restates smaller events too: only what came after those is taken.
     * All is written at once or nothing is, so that whatever cuts it short leaves the old history, which the next
     * top-up again finds to differ.
     *
     * @return false when nothing was stored, for want of the rest.
     */
    private suspend fun storeExchange(symbol: String, fetched: FetchedHistory, deep: Boolean = false, quiet: Boolean = false, onlyNew: Boolean = false): Boolean {
        val held = dao.observeSeries(symbol, CandleInterval.DAY.wireName, clock() - DAILY_KEEP_MS, CANDLE_LIMIT).first()
            .map { it.toDomain() }.associateBy { it.openTimeMillis }
        fun times(bar: Candle): Double = held[bar.openTimeMillis]?.takeIf { it.close > 0 && bar.close > 0 && isFinal(bar) }?.let { it.close / bar.close } ?: 1.0
        fun split(bar: Candle) = times(bar).let { maxOf(it, 1 / it) >= CorporateActions.MIN_GAP }
        fun differs(bar: Candle) = held[bar.openTimeMillis] != null && isFinal(bar) &&
            kotlin.math.abs(held.getValue(bar.openTimeMillis).close - bar.close) > maxOf(bar.close * CLOSE_ROUNDING, CLOSE_TICK)
        suspend fun store(bars: List<Candle>) = storeBars(listOf(CandleBatch(symbol, CandleInterval.DAY, bars)), quiet)

        // Held bars scaled by the gap differ from the announced ratio's by less than a split, as a broker's would.
        val line = held.values.sortedBy { it.openTimeMillis }
        var resized = false
        // Or the other way round, for want of the list: then the held ones know better.
        var bettered = false
        // Both are the app's own arithmetic on the exchange's prices, so any difference is one of scale, at any price.
        fun rescaledHere(bar: Candle) = held[bar.openTimeMillis] != null && isFinal(bar) && kotlin.math.abs(times(bar) - 1) > 1e-6
        val list = if (fetched.sized.values.any { it }) events() else null
        for ((ex, announced) in fetched.sized) {
            val at = line.indexOfFirst { it.openTimeMillis == ex }
            if (at <= 0 || fetched.bars.none { it.openTimeMillis == line[at - 1].openTimeMillis && rescaledHere(it) }) continue
            val byGap = byGap(line, at, if (announced) ratios(symbol, line, at, list) else emptyList())
            if (announced && byGap) resized = true
            if (!announced && !byGap) bettered = true
        }

        var from = fetched
        val since = from.bars.filter(::differs).maxOfOrNull { it.openTimeMillis }
        val after = from.bars.filter { since == null || it.openTimeMillis > since }
        val common = from.bars.filter { it.openTimeMillis in held }.sortedBy { it.openTimeMillis }
        val first = from.bars.minBy { it.openTimeMillis }
        val before = held.values.filter { it.openTimeMillis < first.openTimeMillis }.maxByOrNull { it.openTimeMillis }
        // The end of a hole filled, but not what lies before it, whose scale no bar in both then shows.
        val step = before != null && first.openTimeMillis !in held && before.close > 0 && first.close > 0 &&
            (NseSeries.sessionsBetween(dayOf(before.openTimeMillis), dayOf(first.openTimeMillis)) > NseSeries.HOLE ||
                (before.close / first.close).let { maxOf(it, 1 / it) >= CorporateActions.MIN_GAP })
        if (from.bars.any(::split) || step) {
            if (!deep && (before != null || !from.complete)) {
                val now = clock()
                if (rescaledAt[symbol]?.let { now - it in 0 until DAILY_ASK_GAP_MS } == true) return false
                from = exchange(symbol, DEEP_BARS)
                // Not noted when cut off, which is no answer.
                rescaledAt[symbol] = now
            }
            if (!from.complete || from.bars.isEmpty()) return false
        } else if (!resized && (bettered || common.size > 1 && common.take(2).all(::differs))) {
            store(after)
            return true
        }
        // What the exchange has no more, as before a new name, follows the oldest bar in both.
        val edge = from.bars.filter { it.openTimeMillis in held }.minByOrNull { it.openTimeMillis }?.takeIf { split(it) || resized && rescaledHere(it) }
        val older = if (edge == null) emptyList() else
            CorporateActions.scaled(held.values.filter { it.openTimeMillis < edge.openTimeMillis }, listOf(edge.openTimeMillis to times(edge)))
        // One write, so that whatever cuts it short leaves the old bars whole. All or nothing of a repair.
        store(older + from.bars.filter { resized || !onlyNew || it.openTimeMillis !in held || differs(it) })
        from.stored()
        return true
    }

    /** A history to ask for again: how many bars, and for one scaled by the gap, the newest ex-day bar that shows it. */
    private class Mend(val bars: Int, val gap: Long? = null)

    /**
     * What to ask for to mend [symbol], whose stored bars leave sessions out or were scaled by the gap
     * where the ratio is now listed; null when there is nothing to do.
     * Versions that knew only NSE's series EQ stored none of those a stock spent in BE, and nothing from before them.
     */
    private suspend fun holed(symbol: String, list: PriceEvents?): Mend? {
        val w = warmed[symbol]
        if (w == null || !waiting(w)) gapSized(symbol, list, w?.resized ?: 0)?.let { return it }
        // A hole waits a day after a refusal however many came before: it was never given up on.
        if (w != null && (past(w.mended) || past(w.cut) && clock() - w.cut < DAY_MS)) return null
        val days = dao.openTimesWithVolume(symbol, CandleInterval.DAY.wireName, clock() - DAILY_KEEP_MS).sorted().map(::dayOf)
        if (days.isEmpty()) return null
        val year = dayOf(clock()).minusDays(YEAR_DAYS)
        // A first load brings a year. One ended early by a stay in BE looks like a new listing.
        val hole = NseSeries.sessionsBetween(year, days.first()) > NseSeries.HOLE ||
            days.zipWithNext().any { (a, b) -> NseSeries.sessionsBetween(a, b) > NseSeries.HOLE }
        if (!hole) {
            note(symbol) { it.copy(mended = clock()) }
            return null
        }
        // As far back as is held: a fall across the hole may have been taken for a split, and all before it divided.
        return Mend(barsBackTo(days.first()))
    }

    /**
     * Whether a repair waits: a day after it was cut off or refused, twice as long after each refusal up to a week,
     * and after [MAX_REFUSALS] in a row [REFUSED_PAUSE_MS], so that a long outage does not end the asking for good.
     */
    private fun waiting(w: Warm) = past(w.cut) && clock() - w.cut <
        if (w.refused >= MAX_REFUSALS) REFUSED_PAUSE_MS else DAY_MS * minOf(7L, 1L shl (w.refused - 1).coerceIn(0, 3).toInt())

    private fun barsBackTo(first: java.time.LocalDate): Int {
        if (first >= dayOf(clock()).minusDays(YEAR_DAYS)) return defaultBars(CandleInterval.DAY)
        val windows = java.time.temporal.ChronoUnit.DAYS.between(first, dayOf(clock())).toInt() / (NseHistory.WINDOW_DAYS.toInt() + 1) + 1
        return (windows * BARS_A_WINDOW).coerceIn(defaultBars(CandleInterval.DAY) + 1, DEEP_BARS)
    }

    /**
     * A listed split or bonus after [done] whose ex-day opens at the close before it: scaled by the gap, or a day
     * that opened unmoved, which the same request leaves as it is. The bars are read only for a stock with an event.
     */
    private suspend fun gapSized(symbol: String, list: PriceEvents?, done: Long): Mend? {
        val from = dayOf(clock() - DAILY_KEEP_MS)
        val own = list?.between(symbol, from, dayOf(clock()))?.filter { it.factor != null }
        if (own.isNullOrEmpty()) return null
        val bars = dao.observeSeries(symbol, CandleInterval.DAY.wireName, clock() - DAILY_KEEP_MS, CANDLE_LIMIT).first().map { it.toDomain() }
        val days = bars.map { dayOf(it.openTimeMillis) }
        val found = own.mapNotNull { event ->
            val at = days.indexOfFirst { it >= event.exDate }
            at.takeIf {
                it > 0 && bars[it].openTimeMillis > done && byGap(bars, it, ratios(symbol, bars, it, list)) &&
                    (CorporateActions.announced(list.between(symbol, days[it - 1].plusDays(1), days[it]).orEmpty()) ?: 0.0) >= CorporateActions.MIN_ANNOUNCED
            }
        }
        if (found.isEmpty()) return null
        return Mend(barsBackTo(days[found.min() - 1]), bars[found.max()].openTimeMillis)
    }

    /** The first of [symbols] to mend; those looked at on the way for holes are known to be whole. */
    private suspend fun firstHole(symbols: List<String>): Pair<String, Mend>? {
        val list = events()
        val unseen = symbols.filter { warmed[it]?.mended?.takeIf(::past) == null }
        try {
            val scaled = symbols.firstNotNullOfOrNull { symbol ->
                warmed[symbol].let { w -> if (w != null && waiting(w)) null else gapSized(symbol, list, w?.resized ?: 0) }?.let { symbol to it }
            }
            return scaled ?: unseen.firstNotNullOfOrNull { symbol -> holed(symbol, list)?.let { symbol to it } }
        } finally {
            if (unseen.isNotEmpty()) saveWarmed()
        }
    }

    /** Stocks being asked for again because of the gap, so that a chart and a warm-up do not both ask. */
    private val resizing = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Asks once more for the history of a stock with a hole. One not answered or cut off is tried again in a day. */
    private suspend fun mend(symbol: String, mend: Mend) {
        if (mend.gap != null) return resize(symbol, mend.bars, mend.gap)
        var mine = false
        warmed.compute(symbol) { _, held ->
            val was = held ?: Warm()
            mine = !past(was.mended)
            if (mine) was.copy(mended = clock()) else was
        }
        if (!mine) return
        var got: Fetch? = null
        try {
            got = fetchFallback(symbol, mend.bars, quiet = true, mending = true)
        } finally {
            note(symbol) { answered(it, got).let { w -> if (got == null || got == Fetch.REFUSED) w.copy(mended = 0) else w } }
            saveWarmed()
        }
    }

    /** [w] after a mending that ended in [got], null when it was cut off, which is no refusal. */
    private fun answered(w: Warm, got: Fetch?) = when (got) {
        null -> w.copy(cut = clock())
        Fetch.REFUSED -> w.copy(cut = clock(), refused = w.refused + 1)
        else -> w.copy(refused = 0)
    }

    /** As [mend], but marked only once answered, so that a process killed on the way asks again. */
    private suspend fun resize(symbol: String, bars: Int, gap: Long) {
        if (!resizing.add(symbol)) return
        var got: Fetch? = null
        try {
            got = fetchFallback(symbol, bars, quiet = true, mending = true)
        } finally {
            note(symbol) { answered(it, got).let { w -> if (got == null || got == Fetch.REFUSED) w else w.copy(resized = gap) } }
            saveWarmed()
            resizing -= symbol
        }
    }

    /**
     * Daily bars for many symbols together, keyed by symbol.
     *
     * The scans' read: one query for the whole universe rather than a flow per name.
     * shortcut: past [MANY] names only 400 days are read, to keep 500 stocks in memory; read them in batches if scans need more.
     */
    fun dailySeries(
        symbols: Collection<String>,
        windowMillis: Long = if (symbols.size > MANY) 400 * DAY_MS else keepMillis(CandleInterval.DAY),
        /** Leaves out any bar not yet final, for those that decide on finished sessions. */
        finalOnly: Boolean = false,
    ): Flow<Map<String, List<Candle>>> {
        val wanted = symbols.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.distinct().sorted()
        if (wanted.isEmpty()) return kotlinx.coroutines.flow.flowOf(emptyMap())
        return ticks(WINDOW_TICK_MS, clock)
            .flatMapLatest { now ->
                // Older phones take under a thousand names in one query.
                val parts = wanted.chunked(MANY_NAMES).map { dao.observeMany(it, CandleInterval.DAY.wireName, now - windowMillis) }
                if (parts.size == 1) parts.single() else combine(parts) { rows -> rows.flatMap { it } }
            }
            .map { rows -> rows.groupBy({ it.symbol }, { it.toDomain() }) }
            .let { stored ->
                if (finalOnly) stored.map { all -> all.mapValues { it.value.filter(::isFinal) }.filterValues { it.isNotEmpty() } }
                else combine(stored, forming) { all, open -> all + wanted.filter { it in open }.associateWith { withForming(all[it].orEmpty(), open[it]) } }
            }
            .flowOn(Dispatchers.Default)
    }

    /**
     * Tops up daily bars for followed companies, ahead of anyone asking.
     *
     * So the chart is ready before anyone opens it. Only a few symbols per run, least
     * recently tried first and then oldest, so a fresh install fills in over an hour or two rather than asking for
     * fifteen thousand bars at once; a company with history gets a short top-up. A run
     * for more than one also gives a place to a stored history that has a hole.
     *
     * @return how many were due.
     */
    suspend fun warm(
        symbols: List<String>,
        max: Int = WARM_PER_SYNC,
        /** Only names missing the last finished session, for a source that never sends an unfinished one. */
        upToLastClose: Boolean = false,
        /** Off for a run with too little time for a whole history. */
        mend: Boolean = true,
    ): Int =
        withContext(ioDispatcher) {
            val interval = CandleInterval.DAY
            val oldest = if (upToLastClose) MarketClock.lastCloseMillis(clock()) - DAY_MS else clock() - staleAfterMillis(interval)
            val names = symbols.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.distinct()
            // Followed stocks are always due again after half a day, so a hole waits for no free place.
            val hole = if (mend && max > 1) firstHole(names) else null
            val due = names.filter { it != hole?.first }
                .map { it to newest(it, interval) }
                .filter { (_, newest) ->
                    newest == null || newest <= oldest
                }
                // Untried first, so that stocks that never answer cannot hold the queue; then
                // never-fetched and stalest, so that new names fill in before day-old ones.
                .sortedWith(compareBy({ warmed[it.first]?.tried?.takeIf(::past) ?: Long.MIN_VALUE }, { it.second ?: Long.MIN_VALUE }))
                .take(if (hole != null) max - 1 else max)
            if (due.isEmpty()) {
                hole?.let { mend(it.first, it.second) }
                return@withContext 0
            }

            val started = clock()
            var asked = 0
            val results = ArrayList<Fetch>()
            warming.update { it + 1 }
            try {
                for ((symbol, newest) in due) {
                    // Noted before the request: one that is cut off has had its turn.
                    note(symbol) { it.copy(tried = clock()) }
                    asked++
                    // A first load that was cut short is asked for again, not topped up, but once a
                    // day: a new listing may never be answered in full. With no bars stored, always.
                    val held = dao.count(symbol, interval.wireName)
                    val first = held == 0 || (held < FIRST_LOAD_BARS && warmed.getValue(symbol).let {
                        !past(it.whole) && !(past(it.cut) && clock() - it.cut < DAY_MS)
                    })
                    results += fetchFallback(symbol, if (first) defaultBars(interval) else TOP_UP_BARS, quiet = true)
                }
            } finally {
                warming.update { it - 1 }
                saveWarmed()
                log(
                    "warm-up: asked $asked, stored ${results.count { it == Fetch.STORED }}, " +
                        "empty ${results.count { it == Fetch.EMPTY }}, refused ${results.count { it == Fetch.REFUSED }}, " +
                        "${(clock() - started) / 1000} seconds, cut off ${asked - results.size}"
                )
            }
            hole?.let { mend(it.first, it.second) }
            due.size
        }

    /**
     * How much history is worth keeping, by bar size.
     *
     * Two years of daily bars so the 52-week range has a full window either side of
     * today, three months of five-minute bars for the hourly chart, and ten days of
     * one-minute, which only a broker's history fills. Intraday bars are the ones that accumulate — a single
     * name at one-minute resolution is 375 rows a day — so they get the short lease.
     */
    fun keepMillis(interval: CandleInterval): Long = when (interval) {
        CandleInterval.DAY -> DAILY_KEEP_MS
        CandleInterval.FIVE_MINUTE -> FIVE_MINUTE_KEEP_MS
        CandleInterval.MINUTE -> MINUTE_KEEP_MS
    }

    /**
     * How stale the newest bar may be before a top-up is worth asking for.
     *
     * A daily series is complete until the next close, so re-asking during the day buys
     * nothing but a message. An intraday one is out of date within minutes by
     * construction.
     */
    private fun staleAfterMillis(interval: CandleInterval): Long =
        when (interval) {
            CandleInterval.MINUTE -> 60_000L
            CandleInterval.FIVE_MINUTE -> INTRADAY_STALE_MS
            CandleInterval.DAY -> DAILY_STALE_MS
        }

    internal companion object {
        const val TAG = "CandleRepository"
        const val MANY = 250
        private const val MANY_NAMES = 900

        /** Past this a ten-bar top-up would leave a hole. */
        const val LONG_GAP_MS = 60L * 24 * 60 * 60 * 1000

        const val DAILY_KEEP_MS = 2L * 365 * 24 * 60 * 60 * 1000
        const val INTRADAY_KEEP_MS = 3L * 24 * 60 * 60 * 1000

        const val MINUTE_KEEP_MS = 10L * 24 * 60 * 60 * 1000

        /** So the 15-minute to hourly charts merged from these have a past. */
        const val FIVE_MINUTE_KEEP_MS = 90L * 24 * 60 * 60 * 1000

        /** Above ninety days of five-minute bars (about 4,900) and ten of one-minute (3,000). */
        const val INTRADAY_LIMIT = 6_000

        const val INTRADAY_ASK_GAP_MS = 60_000L
        const val MIN_VOLUME_SESSIONS = 5

        /** Daily bars this old (a long weekend plus a holiday) need topping up. */
        const val HISTORY_STALE_MS = 4L * 24 * 60 * 60 * 1000
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val DAILY_ASK_GAP_MS = 60L * 60 * 1000

        /** Two years of sessions, less holidays. */
        const val DEEP_BARS = 480

        /** Two sources can differ by this much, or by a tick, on one session's close. */
        private const val CLOSE_ROUNDING = 0.005
        private const val CLOSE_TICK = 0.051

        private const val MAX_REFUSALS = 5

        /** How long a repair refused [MAX_REFUSALS] times in a row waits before it is asked for again. */
        private const val REFUSED_PAUSE_MS = 30L * DAY_MS

        /** Held sessions a change of scale is looked for in, together; see [moves]. */
        private const val MIN_RESCALED = 3

        /** The newest held sessions, which may have been made from a quote; see [moves]. */
        private const val QUOTE_BUILT = 2

        const val DAILY_STALE_MS = 12L * 60 * 60 * 1000
        const val INTRADAY_STALE_MS = 5L * 60 * 1000

        /**
         * Bars asked for when the caller has no opinion.
         *
         * Daily is sized to cover a 52-week window with room to spare — 300 trading days
         * is about fourteen months. Intraday is one session plus the tail of the previous
         * one, which is as much as a phone chart can usefully show at that resolution.
         */
        fun defaultBars(interval: CandleInterval): Int =
            if (interval.isIntraday) 400 else 300

        /**
         * Symbols topped up per sync.
         *
         * Small because the sync is frequent. Four every fifteen minutes covers any watchlist
         * worth the name inside an hour, and a first run on a long list spreads its backfill.
         */
        const val WARM_PER_SYNC = 4

        /**
         * Bars in a top-up, once a company already has history.
         *
         * Only the last few sessions can have changed; ten covers a long weekend plus a missed sync.
         */
        const val TOP_UP_BARS = 10

        /** What a warm-up knows of a stock is forgotten after this long without asking for it. */
        private const val WARM_KEEP_MS = 30L * DAY_MS

        /** Sessions in one of NSE's windows, as a history is asked for. */
        private const val BARS_A_WINDOW = 60

        /** What a first load reaches back, in NSE's windows. */
        private const val YEAR_DAYS = 363L

        /** Fewer daily bars than this and the first load may not have finished: a whole one brings about a year. */
        const val FIRST_LOAD_BARS = 200
    }
}

private fun CandleEntity.toDomain() = Candle(
    openTimeMillis = openTimeMillis,
    open = open,
    high = high,
    low = low,
    close = close,
    volume = volume,
)
