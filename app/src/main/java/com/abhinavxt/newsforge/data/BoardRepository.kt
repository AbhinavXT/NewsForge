package com.abhinavxt.newsforge.data

import android.util.Log
import com.abhinavxt.newsforge.core.desk.BoardSnapshot
import com.abhinavxt.newsforge.core.kite.KiteQuote
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.ta.BoardBars
import com.abhinavxt.newsforge.core.ta.BoardScore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate

/** How far a scan has got; [total] is zero until the F&O list is read. */
data class ScanProgress(val done: Int, val total: Int)

/**
 * The F&O order-block board, built on the phone: the universe from NSE's end-of-day file, bars,
 * prices and open interest from the reader's Zerodha login. One scan at a time, in its own
 * scope so that leaving the screen does not stop it.
 */
class BoardRepository(
    private val kite: KiteRepository,
    private val market: MarketDataRepository,
    private val candles: CandleRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val turn = Mutex()
    private var job: Job? = null

    private val boardState = MutableStateFlow<BoardSnapshot?>(null)
    val board: StateFlow<BoardSnapshot?> = boardState.asStateFlow()
    private val progressState = MutableStateFlow<ScanProgress?>(null)
    val progress: StateFlow<ScanProgress?> = progressState.asStateFlow()
    private val errorState = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = errorState.asStateFlow()

    @Volatile private var followedScanAt = 0L

    private class ScanFailed(message: String) : Exception(message)

    /** Scans the whole F&O list unless a scan is already running. */
    @Synchronized
    fun refresh() {
        if (job?.isActive == true) return
        job = scope.launch {
            progressState.value = ScanProgress(0, 0)
            errorState.value = null
            try {
                turn.withLock { scan(only = null)?.let { boardState.value = it } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ScanFailed) {
                errorState.value = e.message
            } catch (e: Exception) {
                Log.w(TAG, "board scan failed", e)
                errorState.value = "The scan failed. Try again."
            } finally {
                progressState.value = null
            }
        }
    }

    /** Scans when there is no board, or the one held has aged in a session or was taken during one now over. */
    fun refreshIfStale() {
        if (!kite.checkLogin()) return
        val held = boardState.value
        val now = clock()
        val open = MarketClock.phase(now) == MarketPhase.OPEN
        val old = held?.takenAtMillis?.let { now - it > STALE_MS } != false
        if (held == null || open && old || !open && held.live) refresh()
    }

    /**
     * A scan of just the [followed] names, for alerts; the board on screen is left alone. Null when
     * another scan is running, one ran within [FOLLOWED_GAP_MS], or it could not be done.
     */
    suspend fun scanFollowed(followed: Set<String>): BoardSnapshot? = withContext(Dispatchers.IO) {
        if (clock() - followedScanAt < FOLLOWED_GAP_MS || !turn.tryLock()) return@withContext null
        try {
            followedScanAt = clock()
            scan(only = followed)
        } catch (e: ScanFailed) {
            Log.w(TAG, "followed scan: ${e.message}")
            null
        } finally {
            turn.unlock()
        }
    }

    private suspend fun scan(only: Set<String>?): BoardSnapshot? {
        fun checkAccess() {
            if (!kite.checkLogin()) throw ScanFailed("Zerodha signed you out. Log in again.")
            if (kite.historyRefusedToday) throw ScanFailed(NO_PLAN)
        }
        checkAccess()
        market.refreshDerivatives()
        val day = market.derivatives().value
        val fileDate = day.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val universe = day.futures.values.filter { !it.index && (only == null || it.symbol in only) }.sortedBy { it.symbol }
        if (universe.isEmpty() || fileDate == null) {
            if (only != null) return null
            throw ScanFailed("Could not read NSE's F&O file. Try again later.")
        }
        // A full board missing most of the list would pass for the whole market.
        fun checkEnough(missing: Int) {
            if (only == null && missing * 2 > universe.size) {
                throw ScanFailed("Prices arrived for too few names, so the board was not rebuilt.")
            }
        }

        val bars = LinkedHashMap<String, List<Candle>>()
        universe.forEachIndexed { i, future ->
            if (only == null) progressState.value = ScanProgress(i, universe.size)
            val got = try {
                BoardBars.lastSessions(candles.boardBars(future.symbol))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "no bars for ${future.symbol}", e)
                emptyList()
            }
            checkAccess()
            if (got.size >= BoardScore.ADX_LEN * 2) bars[future.symbol] = got
            checkEnough(i + 1 - bars.size)
        }
        if (only == null) progressState.value = ScanProgress(universe.size, universe.size)

        val contracts = kite.futures()
        val scanned = universe.filter { it.symbol in bars }
        val keys = scanned.flatMap { future ->
            listOf("NSE:${future.symbol}") + future.expiryOi.keys.mapNotNull { expiry -> contracts[future.symbol]?.get(expiry)?.let { "NFO:$it" } }
        }
        val quotes = HashMap<String, KiteQuote>()
        kite.quotes(keys, quotes)?.let {
            checkAccess()
            // Zerodha words a plan refusal as a missing permission.
            throw ScanFailed(if (it.contains("permission", ignoreCase = true)) NO_PLAN else it)
        }

        val now = clock()
        // The last trade says which session the prices are from, holidays included.
        val tradedAt = scanned.mapNotNull { quotes["NSE:${it.symbol}"]?.lastTradeMillis }.maxOrNull()
            ?: MarketClock.lastCloseMillis(now)
        val session = dayOf(tradedAt)
        val live = MarketClock.phase(now) == MarketPhase.OPEN && session == dayOf(now)

        val scored = scanned.mapNotNull { future ->
            val quote = quotes["NSE:${future.symbol}"] ?: return@mapNotNull null
            val quoted = quote.previousClose?.let { (quote.last - it) / it * 100 }
            // Outside the session Kite may have reset the previous close to the last price.
            val change = if (live) quoted else BoardBars.dayChangePercent(bars.getValue(future.symbol)) ?: quoted
            val liveOi = contracts[future.symbol].orEmpty().mapNotNull { (expiry, name) ->
                quotes["NFO:$name"]?.openInterest?.let { expiry to it }
            }.toMap()
            BoardScore.analyze(future.symbol, bars.getValue(future.symbol), quote.last, change, future.oiChangePercentAt(fileDate, session, liveOi))
        }
        checkEnough(universe.size - scored.size)
        return BoardScore.snapshot(
            scored = scored,
            takenAtMillis = if (live) now else tradedAt,
            live = live,
            sectorOf = { SeedSymbols.SECTORS.sectorOf(it)?.label },
            // Every followed name can ring, however it ranks among the others.
            top = if (only == null) BoardScore.TOP_N else Int.MAX_VALUE,
            listed = universe.size,
        )
    }

    private fun dayOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    private companion object {
        const val TAG = "Board"
        const val STALE_MS = 5L * 60 * 1000
        const val FOLLOWED_GAP_MS = 5L * 60 * 1000
        const val NO_PLAN = "Zerodha refuses price history to this Kite key. The board needs a paid Kite Connect plan."
    }
}
