package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.portfolio.Dividends
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * The market's dividends by symbol. [covered] is the span of ex-dates read for the whole market:
 * inside it a company that is not listed paid nothing, outside it nothing is known.
 */
class DividendBook(val covered: ClosedRange<LocalDate>?, val bySymbol: Map<String, ShareEvents>)

/**
 * Keeps NSE's dividend rows in [cacheDir]. They arrive through [seen] with the answers
 * [PriceEventRepository] fetches; the only request made here is for the year before, when the
 * store does not reach that far.
 *
 * The rows are kept as NSE gave them, oldest first, and read again each time, so a later revision
 * of a dividend is settled by the same rule as within one answer ([Dividends.parse]).
 */
class DividendRepository(
    /** NSE's rows for ex-dates from the first day to the second; null when it will not answer. */
    private val fetch: suspend (LocalDate, LocalDate) -> List<Map<String, String?>>?,
    cacheDir: File,
    /** The price events already held, for the splits and bonuses; never a request. */
    private val prices: suspend () -> PriceEvents?,
    /** The app's version code: an update may ask again after giving up. */
    private val version: Long,
    private val clock: () -> Long = System::currentTimeMillis,
    // shortcut: a floor for the year's answer, as PriceEventRepository has for its first.
    private val minYearRows: Int = 1000,
    private val maxRows: Int = MAX_ROWS,
) {
    private val file = File(cacheDir, "dividends.txt")
    private val triesFile = File(cacheDir, "dividends_tries.txt")
    private val lock = Mutex()

    private data class Store(val from: LocalDate?, val to: LocalDate?, val rows: List<Map<String, String>>)

    /**
     * Takes in the dividend rows of an answer for ex-dates from [from] on, complete up to [to];
     * rows of other kinds are dropped.
     */
    @Synchronized
    fun seen(rows: List<Map<String, String?>>, from: LocalDate, to: LocalDate) {
        val today = today()
        val oldest = today.minusYears(KEPT_YEARS)
        val old = load()
        val listed = LinkedHashSet(rows.mapNotNull(::kept))
        val held = old.rows.toSet()
        // A held row the answer should have had and does not was withdrawn or revised. The answer
        // reaches as far as its last ex-date of any kind, days ahead included. It is dropped only
        // where the next top-up asks again, so a row an answer merely missed comes back; an older
        // one stays, counted as the oldest.
        val reach = maxOf(to, rows.mapNotNull { Dividends.rowDate(it) }.maxOrNull() ?: to)
        val (missing, standing) = old.rows.partition { it !in listed && date(it)!! in from..reach }
        val older = missing.filter { date(it)!! < to.minusDays(ASKED_AGAIN_DAYS) }
        var all = (older + standing + listed.filter { it !in held }).filter { date(it)!! >= oldest }
        // Over the cap the earliest ex-dates go, whole days at a time, and are no longer claimed.
        var cut: LocalDate? = null
        if (all.size > maxRows) {
            val last = all.map { date(it)!! }.sorted()[all.size - maxRows - 1]
            all = all.filter { date(it)!! > last }
            cut = last.plusDays(1)
        }
        var start = from
        var end = minOf(to, today)
        if (old.from != null && old.to != null) {
            if (start <= old.to.plusDays(1) && old.from <= end.plusDays(1)) {
                start = minOf(start, old.from)
                end = maxOf(end, old.to)
            } else if (old.to > end) {
                // Apart: only the later span is claimed, never the days between.
                start = old.from
                end = old.to
            }
        }
        save(Store(maxOf(start, oldest, cut ?: oldest), end, all))
    }

    /** What is held, after the year before has been asked for if need be; null when nothing was ever read. */
    suspend fun events(): DividendBook? {
        backfill()
        return held()
    }

    /** As [events], from what is on the phone, asking NSE for nothing. */
    suspend fun held(): DividendBook? {
        val priced = prices()?.all.orEmpty().groupBy { it.symbol }
        return withContext(Dispatchers.IO) {
            val store = synchronized(this@DividendRepository) { load() }
            val covered = covered(store) ?: return@withContext null
            val bySymbol = Dividends.dividendRows(store.rows).mapValues { (symbol, e) -> withActions(e, priced[symbol].orEmpty()) }
            DividendBook(covered, bySymbol)
        }
    }

    /**
     * Asks for the last [BACK_DAYS] days, in two halves, when the store starts less than a year
     * ago: once a day, and after [MAX_TRIES] days without a whole answer not again until the app
     * is updated. The span then stays short, so what it does not show is not known. Nothing is
     * asked before the price events have been read once: their first read brings two years
     * through [seen].
     */
    suspend fun backfill() = lock.withLock {
        withContext(Dispatchers.IO) {
            val today = today()
            val from = synchronized(this@DividendRepository) { load() }.from
            if (from != null && from <= today.minusDays(365)) return@withContext
            if (prices() == null) return@withContext
            val tries = loadTries()
            val failed = if (tries.version == version) tries.failed else 0
            if (tries.day == today && tries.version == version || failed >= MAX_TRIES) return@withContext
            // Counted before the answer, so that a process killed mid-request still waits.
            saveTries(Tries(today, failed + 1, version))
            val start = today.minusDays(BACK_DAYS)
            val middle = today.minusDays(BACK_DAYS / 2)
            val older = ask(start, middle, middle) ?: return@withContext
            // The days ahead come with the second half, so announced dividends need not wait a day.
            val newer = ask(middle.plusDays(1), today.plusDays(AHEAD_DAYS), today) ?: return@withContext
            runCatching { seen(older + newer, start, today) }.onSuccess { saveTries(Tries(today, 0, version)) }
        }
    }

    private suspend fun ask(start: LocalDate, end: LocalDate, pastEnd: LocalDate): List<Map<String, String?>>? =
        // Half a year's answer holds far more than a quarter of a year's floor.
        fetch(start, end)?.takeIf { it.size >= minYearRows / 4 && wholeAnswer(it, start, pastEnd) }

    /**
     * A read a few days old still stands for today: ex-dates are announced more than that far
     * ahead, so those since the read were in it.
     */
    private fun covered(store: Store): ClosedRange<LocalDate>? {
        val from = store.from ?: return null
        val today = today()
        var to = store.to ?: return null
        if (ChronoUnit.DAYS.between(to, today) in 0..STANDS_DAYS) to = today
        // Dated ahead of the clock: read at an unknown time, so no day up to now is claimed.
        if (to > today) return null
        return from..to
    }

    /** [e] with the splits, bonuses and demergers of [actions]; a moved one is held on both dates and counts once. */
    private fun withActions(e: ShareEvents, actions: List<PriceEvent>): ShareEvents {
        val once = actions.sortedByDescending { it.exDate }.fold(ArrayList<PriceEvent>()) { kept, a ->
            if (kept.none { it.action == a.action && it.factor == a.factor && ChronoUnit.DAYS.between(a.exDate, it.exDate) <= SAME_ACTION_DAYS }) kept += a
            kept
        }.sortedBy { it.exDate }
        // A price factor is the new price over the old; shares go the other way.
        fun shares(vararg kinds: PriceAction) = once.filter { it.action in kinds }.mapNotNull { a -> a.factor?.let { a.exDate to 1 / it } }
        return e.copy(
            factors = shares(PriceAction.BONUS, PriceAction.SPLIT, PriceAction.CONSOLIDATION),
            bonuses = shares(PriceAction.BONUS),
            demergers = once.filter { it.action == PriceAction.DEMERGER }.map { it.exDate }.distinct(),
        )
    }

    /** [row] with the fields that are stored, or null when it is not a dividend on a share with a readable ex-date. */
    private fun kept(row: Map<String, String?>): Map<String, String>? {
        val out = LinkedHashMap<String, String>()
        KEYS.forEach { key ->
            val value = row[key] ?: ALIASES[key]?.let { row[it] } ?: return@forEach
            out[key] = value.replace(BREAKS, " ")
        }
        val book = Dividends.dividendRows(listOf(out)).values.firstOrNull() ?: return null
        return out.takeIf { book.payouts.isNotEmpty() || book.unpriced.isNotEmpty() }
    }

    private fun date(row: Map<String, String>): LocalDate? = Dividends.rowDate(row)

    private fun today(): LocalDate = Instant.ofEpochMilli(clock()).atZone(IST).toLocalDate()

    /**
     * A line that cannot be read is skipped. Then, or without a readable header, no span is
     * claimed, and [events] gives null until another read is taken in.
     */
    private fun load(): Store {
        val lines = try {
            file.readLines()
        } catch (_: IOException) {
            emptyList()
        }
        val header = lines.firstOrNull()?.split(' ')?.takeIf { it.size == 2 }
        val span = header?.let { h -> runCatching { LocalDate.parse(h[0]) to LocalDate.parse(h[1]) }.getOrNull() }
        val rows = lines.mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size != KEYS.size + 1 || parts.last() != END) return@mapNotNull null
            val row = KEYS.zip(parts).filter { it.second.isNotEmpty() }.toMap()
            row.takeIf { date(it) != null }
        }
        // A line lost means a dividend lost: the span is no longer known to be complete.
        val whole = span != null && rows.size == lines.size - 1
        return Store(span?.first.takeIf { whole }, span?.second.takeIf { whole }, rows)
    }

    private fun save(store: Store) = write(
        file,
        buildString {
            append("${store.from} ${store.to}")
            store.rows.forEach { row ->
                append('\n')
                KEYS.forEach { append(row[it].orEmpty()).append('\t') }
                append(END)
            }
        },
    )

    /** Kept on disk. [failed] counts the days asked without a whole answer. */
    private data class Tries(val day: LocalDate = LocalDate.MIN, val failed: Int = 0, val version: Long = 0)

    private fun loadTries(): Tries = try {
        val f = triesFile.readText().split(' ')
        Tries(LocalDate.parse(f[0]), f[1].toInt(), f[2].toLong())
    } catch (_: IOException) {
        Tries()
    } catch (_: RuntimeException) {
        Tries()
    }

    private fun saveTries(tries: Tries) = with(tries) { write(triesFile, "$day $failed $version") }

    private fun write(to: File, text: String) {
        try {
            val part = File(to.path + ".part")
            part.writeText(text)
            if (!part.renameTo(to)) part.delete()
        } catch (_: IOException) {
            // Asked for or heard again another day.
        }
    }

    private companion object {
        val IST: ZoneId = ZoneId.of("Asia/Kolkata")
        val KEYS = listOf("symbol", "exDate", "recDate", "faceVal", "series", "caBroadcastDate", "subject")
        val ALIASES = mapOf("exDate" to "exdate", "recDate" to "recordDate", "subject" to "purpose")
        val BREAKS = Regex("[\\t\\r\\n]+")
        // Closes each line, so that one cut short is not read.
        const val END = "."
        const val BACK_DAYS = 400L
        const val AHEAD_DAYS = 30L
        // PriceEventRepository's overlap: how far back each top-up asks.
        const val ASKED_AGAIN_DAYS = 30L
        const val KEPT_YEARS = 2L
        // Two years are some 5,000 dividend rows.
        const val MAX_ROWS = 20_000
        const val STANDS_DAYS = 5L
        const val SAME_ACTION_DAYS = 30L
        const val MAX_TRIES = 3
    }
}
