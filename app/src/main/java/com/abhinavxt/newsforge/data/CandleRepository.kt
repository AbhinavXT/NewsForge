@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.abhinavxt.newsforge.data

import android.util.Log
import com.abhinavxt.newsforge.core.desk.Candles
import com.abhinavxt.newsforge.core.ta.BoardBars
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleBatch
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.data.db.CANDLE_LIMIT
import com.abhinavxt.newsforge.data.db.CandleDao
import com.abhinavxt.newsforge.data.db.CandleEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Price history for one company at a time.
 *
 * The app holds no broker credentials and should not — see
 * [com.abhinavxt.newsforge.core.quote.ExchangeQuotes] for the same reasoning about
 * quotes. Kite lives on the desk, so this asks rather than fetches: it publishes a line
 * to the bridge, and the answer arrives on an ordinary poll like everything else the desk
 * sends.
 *
 * That makes the round trip slow and unreliable in a way an HTTP call is not — the desk
 * may be asleep, and the reply lands whenever the next poll runs. Which is the whole
 * reason the bars are cached: a company opened a second time draws immediately from what
 * is already stored, and the request that goes out alongside is a top-up rather than the
 * thing being waited on.
 *
 * Deliberately knows nothing about [DeskRepository]. It is handed a function that sends a
 * line, so the separation the two stores already keep — the desk's messages never reach
 * the article store, the article store never reaches the bridge — holds here too.
 */
class CandleRepository(
    private val dao: CandleDao,
    /**
     * Publishes a line to the desk and returns an error to show, or null when it went.
     *
     * Wired to `DeskRepository::send`. A function rather than the repository so this can
     * be exercised without a bridge, and so nothing here can reach the rest of the desk.
     */
    private val publish: suspend (String) -> String?,
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * Daily bars from somewhere other than the desk, for when the desk cannot be asked.
     *
     * Wired to the exchange's history endpoint. Tried only when publishing fails — no
     * bridge configured, or the bridge refusing — never when the desk is merely slow, so
     * Kite's adjusted bars stay the ones stored wherever the desk is in use.
     */
    private val fallback: (suspend (symbol: String, bars: Int) -> List<Candle>?)? = null,
    /**
     * Today's intraday bars from the exchange's price line, for readers without the desk.
     *
     * Tried when publishing fails, and when the desk has sent no intraday bars for
     * [DESK_SILENT_MS] — configured but switched off. The bars carry no volume, so they
     * never replace a desk bar that has some.
     */
    private val intradayFallback: (suspend (symbol: String, minutes: Int) -> List<Candle>?)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Bars from the reader's own broker for this many days back; null when it has none to give. Asked before everyone else. */
    private val broker: (suspend (symbol: String, interval: CandleInterval, days: Int) -> List<Candle>?)? = null,
) {
    /** What the broker has sent in full since the app started; after that only the newest days are asked for. */
    private val brokerFilled = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private suspend fun fetchBroker(symbol: String, interval: CandleInterval): Boolean {
        val source = broker ?: return false
        val key = "$symbol/${interval.wireName}"
        val newest = dao.newestOpenTime(symbol, interval.wireName)
        val days = if (key in brokerFilled && newest != null) ((clock() - newest) / DAY_MS).toInt() + 1 else (keepMillis(interval) / DAY_MS).toInt()
        val bars = source(symbol, interval, days)
        if (bars.isNullOrEmpty()) return false
        storeBars(listOf(CandleBatch(symbol, interval, bars)))
        brokerFilled += key
        return true
    }

    /** When the desk last delivered intraday bars; zero when it never has. */
    @Volatile
    private var deskIntradayAt = 0L

    /** Per symbol and size, when the exchange's line was last fetched. */
    private val intradayAskedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Per symbol, when an alert last asked for a missing daily bar. */
    private val dailyAskedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Whether the bars in hand are the desk's or the exchange's stand-ins. */
    val deskSilent: Boolean get() = clock() - deskIntradayAt > DESK_SILENT_MS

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
            .flowOn(Dispatchers.Default)
    }

    /**
     * Stores a batch the desk sent.
     *
     * Upsert, not insert: the newest bar is still forming while the session runs, and the
     * desk re-sends it each time it is asked. Every arrival of it is a better reading of
     * the same interval.
     */
    /**
     * Daily bars for one company now, fetching from [fallback] first when the phone holds
     * too few or they have gone stale. For research and ranking, which need an answer in
     * this call rather than a chart that fills in when the desk replies.
     *
     * @param upToLastClose also fetch when the last finished session is missing, at most
     *   once an hour per symbol: for alerts, which compare today with the session before.
     */
    suspend fun dailyBars(symbol: String, wanted: Int = 250, upToLastClose: Boolean = false): List<Candle> {
        val key = symbol.trim().uppercase()
        val held = series(key, CandleInterval.DAY).first()
        val oldest = if (upToLastClose) {
            com.abhinavxt.newsforge.core.rank.MarketClock.lastCloseMillis(clock()) - DAY_MS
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
        // The desk first, as everywhere else: Kite's adjusted bars are the better ones.
        // Its answer arrives on the bridge, so give it a few seconds before asking NSE.
        if (request(key, CandleInterval.DAY)) {
            repeat(DESK_WAIT_STEPS) {
                kotlinx.coroutines.delay(DESK_WAIT_STEP_MS)
                val now = series(key, CandleInterval.DAY).first()
                if (enough(now)) return now
            }
            withContext(ioDispatcher) { fetchFallback(key, defaultBars(CandleInterval.DAY)) }
        }
        return series(key, CandleInterval.DAY).first().ifEmpty { held }
    }

    /**
     * Up to two years of daily bars for a backtest: what the phone holds when it holds
     * [wanted] fresh ones, otherwise NSE's history read in full. Straight to NSE rather
     * than the desk, whose answer arrives later on the bridge and is sized for charts.
     */
    suspend fun deepDailyBars(symbol: String, wanted: Int = DEEP_BARS): List<Candle> {
        val key = symbol.trim().uppercase()
        val held = series(key, CandleInterval.DAY).first()
        val fresh = held.isNotEmpty() && clock() - held.last().openTimeMillis <= HISTORY_STALE_MS
        if (held.size >= wanted * 9 / 10 && fresh) return held
        withContext(ioDispatcher) { fetchFallback(key, wanted) }
        return series(key, CandleInterval.DAY).first().ifEmpty { held }
    }

    /**
     * The mean volume of the last [sessions] completed daily bars, or null without enough.
     * The yardstick for an exchange quote's relative volume.
     */
    suspend fun averageDailyVolume(symbol: String, sessions: Int = 20): Double? {
        val bars = series(symbol.trim().uppercase(), CandleInterval.DAY).first()
        val dayStart = java.time.Instant.ofEpochMilli(clock()).atZone(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE)
            .toLocalDate().atStartOfDay(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE).toInstant().toEpochMilli()
        val done = bars.filter { it.openTimeMillis < dayStart && it.volume > 0 }.takeLast(sessions)
        if (done.size < MIN_VOLUME_SESSIONS) return null
        return done.map { it.volume }.average()
    }

    /** Bars from the desk. Notes that the desk is answering for intraday sizes. */
    suspend fun store(batches: List<CandleBatch>) {
        if (batches.any { it.interval.isIntraday && it.candles.isNotEmpty() }) deskIntradayAt = clock()
        storeBars(batches)
    }

    private suspend fun storeBars(batches: List<CandleBatch>) = withContext(ioDispatcher) {
        if (batches.isEmpty()) return@withContext
        for (batch in batches) {
            dao.upsertAll(
                batch.candles.map { candle ->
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
        Log.i(TAG, "candles: ${batches.joinToString { "${it.symbol}/${it.interval.wireName}=${it.candles.size}" }}")
    }

    /**
     * Asks the desk for a history, unless one recent enough is already held.
     *
     * The gap check is on the newest stored bar rather than on when the last request was
     * made. Asking again for bars already on the phone is the cost this avoids, and the
     * desk may have ignored the previous request entirely — in which case a
     * request-time check would wait out the gap having received nothing.
     *
     * @return true when a line was actually published — so a caller can wait for a reply
     *   it has reason to expect, and not poll the bridge for one it never asked for.
     */
    suspend fun request(
        symbol: String,
        interval: CandleInterval,
        bars: Int = defaultBars(interval),
    ): Boolean = withContext(ioDispatcher) {
        val wanted = symbol.trim().uppercase()
        val newest = dao.newestOpenTime(wanted, interval.wireName)
        val held = dao.count(wanted, interval.wireName)
        val fresh = newest != null &&
            clock() - newest < staleAfterMillis(interval) &&
            held >= bars / 2
        if (fresh) return@withContext false
        // Already stored, so there is no reply for the caller to wait for.
        if (fetchBroker(wanted, interval)) return@withContext false
        val failure = publish(Candles.request(wanted, interval, bars))
        if (failure != null) {
            Log.w(TAG, "candle request for $wanted: $failure")
            if (interval == CandleInterval.DAY) fetchFallback(wanted, bars)
        }
        if (interval.isIntraday && (failure != null || deskSilent)) fetchIntradayFallback(wanted, interval)
        failure == null
    }

    /**
     * Today's bars from [intradayFallback], stored where no desk bar with volume already is.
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
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "exchange intraday for $symbol failed", e)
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
        val newest = dailySeries(quotes.map { it.symbol }, windowMillis = 14 * DAY_MS).first().mapValues { it.value.last() }
        storeBars(quotes.mapNotNull { q ->
            val bar = newest[q.symbol]?.let { com.abhinavxt.newsforge.core.ta.ChartBars.nextSession(it, q) } ?: return@mapNotNull null
            CandleBatch(q.symbol, CandleInterval.DAY, listOf(bar))
        })
    }

    /** Pulls a year of daily bars from [fallback] and stores them; quiet on failure. */
    private suspend fun fetchFallback(symbol: String, bars: Int) {
        if (fetchBroker(symbol, CandleInterval.DAY)) return
        val source = fallback ?: return
        val fetched = try {
            source(symbol, bars)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "fallback history for $symbol failed", e)
            null
        }
        if (!fetched.isNullOrEmpty()) storeBars(listOf(CandleBatch(symbol, CandleInterval.DAY, fetched)))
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
    ): Flow<Map<String, List<Candle>>> {
        val wanted = symbols.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.distinct().sorted()
        if (wanted.isEmpty()) return kotlinx.coroutines.flow.flowOf(emptyMap())
        return ticks(WINDOW_TICK_MS, clock)
            .flatMapLatest { now ->
                dao.observeMany(wanted, CandleInterval.DAY.wireName, now - windowMillis)
            }
            .map { rows -> rows.groupBy({ it.symbol }, { it.toDomain() }) }
            .flowOn(Dispatchers.Default)
    }

    /**
     * Tops up daily bars for followed companies, ahead of anyone asking.
     *
     * Opening a followed ticker used to mean a request crossing the bridge and a wait on
     * the desk — ten seconds of placeholder for data that could have been sitting there.
     * The sync already runs every fifteen minutes and already knows the watchlist, so the
     * chart can simply be ready.
     *
     * Two things keep this from flooding the bridge. Only a few symbols per run, oldest
     * first, so a fresh install fills in over an hour or two rather than asking for
     * fifteen thousand bars at once. And a company that already has history gets a short
     * top-up rather than the full backfill — the last few sessions are all that can have
     * changed, and that is one message instead of five.
     *
     * @return how many requests were published.
     */
    suspend fun warm(
        symbols: List<String>,
        max: Int = WARM_PER_SYNC,
        /** Only names missing the last finished session, for a source that never sends an unfinished one. */
        upToLastClose: Boolean = false,
    ): Int =
        withContext(ioDispatcher) {
            val interval = CandleInterval.DAY
            val oldest = if (upToLastClose) com.abhinavxt.newsforge.core.rank.MarketClock.lastCloseMillis(clock()) - DAY_MS else clock() - staleAfterMillis(interval)
            val due = symbols
                .map { it.trim().uppercase() }
                .filter { it.isNotEmpty() }
                .distinct()
                .map { it to dao.newestOpenTime(it, interval.wireName) }
                .filter { (_, newest) ->
                    newest == null || newest <= oldest
                }
                // Never-fetched first, then stalest. A watchlist added to yesterday should
                // fill the new names in before re-topping the ones that are a day old.
                .sortedBy { it.second ?: Long.MIN_VALUE }
                .take(max)

            var sent = 0
            for ((symbol, newest) in due) {
                val bars = if (newest == null) defaultBars(interval) else TOP_UP_BARS
                if (request(symbol, interval, bars)) sent++
            }
            if (sent > 0) Log.i(TAG, "warmed $sent of ${due.size} due symbols")
            sent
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

    private companion object {
        const val TAG = "CandleRepository"
        const val MANY = 250

        const val DAILY_KEEP_MS = 2L * 365 * 24 * 60 * 60 * 1000
        const val INTRADAY_KEEP_MS = 3L * 24 * 60 * 60 * 1000

        const val MINUTE_KEEP_MS = 10L * 24 * 60 * 60 * 1000

        /** So the 15-minute to hourly charts merged from these have a past. */
        const val FIVE_MINUTE_KEEP_MS = 90L * 24 * 60 * 60 * 1000

        /** Above ninety days of five-minute bars (about 4,900) and ten of one-minute (3,000). */
        const val INTRADAY_LIMIT = 6_000

        /** A desk that has sent no intraday bars for this long is treated as off. */
        const val DESK_SILENT_MS = 30L * 60 * 1000
        const val INTRADAY_ASK_GAP_MS = 60_000L
        const val MIN_VOLUME_SESSIONS = 5

        /** Daily bars this old (a long weekend plus a holiday) need topping up. */
        const val HISTORY_STALE_MS = 4L * 24 * 60 * 60 * 1000
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val DAILY_ASK_GAP_MS = 60L * 60 * 1000

        /** Two years of sessions, less holidays. */
        const val DEEP_BARS = 480
        private const val DESK_WAIT_STEPS = 4
        private const val DESK_WAIT_STEP_MS = 750L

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
         * Small because the sync is frequent, and because each one is a round trip to
         * Kite on the desk's side under a three-per-second rate limit. Four every fifteen
         * minutes covers any watchlist worth the name inside an hour, and a first run on
         * a long list spreads its backfill instead of asking for fifty histories at once.
         */
        const val WARM_PER_SYNC = 4

        /**
         * Bars in a top-up, once a company already has history.
         *
         * Only the last few sessions can have changed, and the newest bar is re-sent
         * anyway to correct the one that was still forming. Ten covers a long weekend
         * plus a missed sync, and fits in a single message where a full backfill takes
         * five — which is the difference between this running twice a day per symbol and
         * being too expensive to run at all.
         */
        const val TOP_UP_BARS = 10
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
