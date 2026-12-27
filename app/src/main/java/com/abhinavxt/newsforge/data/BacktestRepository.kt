package com.abhinavxt.newsforge.data

import android.content.Context
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.research.BacktestConfig
import com.abhinavxt.newsforge.core.research.BacktestReport
import com.abhinavxt.newsforge.core.research.BuyStrengthScorer
import com.abhinavxt.newsforge.core.research.CalibrationBucket
import com.abhinavxt.newsforge.core.research.Horizon
import com.abhinavxt.newsforge.core.research.Pillar
import com.abhinavxt.newsforge.core.research.PredictionReport
import com.abhinavxt.newsforge.core.research.StrengthBacktest
import com.abhinavxt.newsforge.core.research.Verdict
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** What the scorer has learned from the last backtest, kept between runs. */
data class StrengthTuning(
    /** Weights the reader switched on; empty for the shipped ones. */
    val applied: Map<Pillar, Double> = emptyMap(),
    /** The last backtest's suggestion, whether or not it was applied. */
    val suggested: Map<Pillar, Double> = emptyMap(),
    val suggestionBeatShipped: Boolean = false,
    /** Score bands from the last backtest and how they went, for the live report. */
    val calibration: List<CalibrationBucket> = emptyList(),
    val calibrationSessions: Int = 10,
    val calibrationUniverse: String? = null,
    /** The horizon that backtest scored at; swing when kept before this was. */
    val calibrationHorizon: Horizon = Horizon.SWING,
    val lastRunMillis: Long? = null,
    /** Per pillar, what the live scores' own record multiplies its weight by. */
    val learned: Map<Pillar, Double> = emptyMap(),
    /** Per kind of news, how far to trust it, learned from what followed. */
    val newsTrust: Map<Category, Double> = emptyMap(),
    /** Clear live calls per verdict, right to wrong, for the stock report. */
    val record: Map<Verdict, Pair<Int, Int>> = emptyMap(),
    /** Scoring days behind each entry of [record]; missing means not known. */
    val recordDays: Map<Verdict, Int> = emptyMap(),
    /** Whether [learned] and [newsTrust] count; the reader can switch them off. */
    val learning: Boolean = true,
) {
    /** The weights live scores use, or null for the shipped ones. */
    val active: Map<Pillar, Double>?
        get() = (applied + if (learning) learned.mapValues { (p, m) -> BuyStrengthScorer.weightOf(p, applied) * m } else emptyMap())
            .takeIf { it.isNotEmpty() }

    /** Makes live scores use what this holds. */
    internal fun switchOn() {
        BuyStrengthScorer.activeWeights = active
        BuyStrengthScorer.newsTrust = newsTrust.takeIf { learning && it.isNotEmpty() }
    }

    /**
     * How likely a call like [verdict] is to be right, 0–1, from the live record: pulled
     * toward a coin toss by [PRIOR] imaginary calls, so a lucky start does not read as skill.
     */
    fun confidence(verdict: Verdict): Double? {
        val (right, wrong) = record[verdict] ?: return null
        if (right + wrong < MIN_CALLS) return null
        return (right + PRIOR / 2.0) / (right + wrong + PRIOR)
    }

    /** The historical record of scores near [score], when the last backtest has one worth quoting. */
    fun near(score: Int): CalibrationBucket? =
        calibration.firstOrNull { score in it.from..it.to }?.takeIf { it.count >= MIN_BUCKET }

    companion object {
        const val MIN_BUCKET = 40
        const val MIN_CALLS = 10
        private const val PRIOR = 20
    }
}

/**
 * Runs the buy-strength backtest on a universe: two years of bars per stock from the
 * phone or NSE, a few at a time, then the replay off the main thread.
 *
 * Keeps what the reader should carry forward: the calibration table the stock report
 * quotes ("scores like this went on to..."), and pillar weights, which change the live
 * score only once the reader applies them.
 */
class BacktestRepository(
    context: Context,
    private val market: MarketDataRepository,
    private val candles: CandleRepository,
    private val news: NewsRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val prefs = context.applicationContext.getSharedPreferences("strength_backtest", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())
    val tuning: StateFlow<StrengthTuning> = state.asStateFlow()

    init {
        state.value.switchOn()
    }

    enum class Phase { MEMBERS, BARS, SCORING }

    /**
     * @param progress (phase, done, total) as the run moves on.
     */
    suspend fun run(
        universe: ScanUniverse,
        config: BacktestConfig,
        progress: (Phase, Int, Int) -> Unit,
    ): BacktestReport = coroutineScope {
        progress(Phase.MEMBERS, 0, 0)
        val series = series(universe) { done, total -> progress(Phase.BARS, done, total) }
        val symbols = series.keys

        val sectors = symbols.mapNotNull { s -> SeedSymbols.SECTORS.sectorOf(s)?.let { s to it } }.toMap()
        val nifty = guard { market.indexYear("NIFTY 50", "5Y") }.orEmpty()
            .associate { (at, close) -> java.time.Instant.ofEpochMilli(at).atZone(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE).toLocalDate() to close }
        val job = currentCoroutineContext().job
        val report = withContext(Dispatchers.Default) {
            StrengthBacktest.run(series, config.copy(sectors = sectors, indexCloses = nifty)) { done, total ->
                if (!job.isActive) throw CancellationException("backtest cancelled")
                progress(Phase.SCORING, done, total)
            }
        }
        save(report, universe, config.horizon)
        report
    }

    /** The followed companies, or an index's members; empty when there are none to be had. */
    suspend fun symbols(universe: ScanUniverse): List<String> = when (val index = universe.index) {
        null -> news.watchlist().first()
        else -> guard { market.members(index) }.orEmpty()
    }.map { it.trim().uppercase(Locale.US) }.filter { it.isNotEmpty() }.distinct()

    /** Those of [symbols] that [dailyHistory] gave on less history than there is. */
    fun cutShort(symbols: Collection<String>): Set<String> = symbols.filter(candles::cutShort).toSet()

    /**
     * Finished daily bars for a strategy test, up to the two years the phone keeps, a few stocks
     * at a time. A stock whose history could not be read is there with no bars; one not reached
     * within [withinMillis] is not there at all.
     */
    suspend fun dailyHistory(
        symbols: List<String>,
        withinMillis: Long = Long.MAX_VALUE,
        progress: (Int, Int) -> Unit = { _, _ -> },
    ): Map<String, List<Candle>> {
        val fetched = AtomicInteger()
        progress(0, symbols.size)
        return readWithin(symbols, withinMillis, PARALLEL) { s ->
            guard { candles.testBars(s) }.orEmpty().also { progress(fetched.incrementAndGet(), symbols.size) }
        }
    }

    /** Two years of daily bars for every stock in [universe]. */
    suspend fun series(universe: ScanUniverse, progress: (Int, Int) -> Unit): Map<String, List<com.abhinavxt.newsforge.core.quote.Candle>> = coroutineScope {
        val symbols = symbols(universe).take(MAX_SYMBOLS)
        if (symbols.isEmpty()) throw IllegalStateException(if (universe.index == null) "You follow no companies yet." else "NSE did not send the index's members.")

        val gate = Semaphore(PARALLEL)
        var fetched = 0
        progress(0, symbols.size)
        symbols.map { s ->
            async {
                val bars = gate.withPermit { guard { candles.deepDailyBars(s) }.orEmpty() }
                synchronized(this@BacktestRepository) { fetched++ }
                progress(fetched, symbols.size)
                s to bars
            }
        }.awaitAll().filter { it.second.isNotEmpty() }.toMap()
    }

    /** Keeps the calibration and the suggested weights; leaves the applied ones alone. */
    @Synchronized
    private fun save(report: BacktestReport, universe: ScanUniverse, horizon: Horizon) {
        val next = state.value.copy(
            suggested = report.tuned?.weights.orEmpty(),
            suggestionBeatShipped = report.tuned?.improves == true,
            calibration = report.calibration.takeIf { report.observations >= MIN_OBSERVATIONS } ?: state.value.calibration,
            calibrationSessions = StrengthBacktest.HORIZONS[report.mainHorizon],
            calibrationUniverse = universe.label,
            calibrationHorizon = horizon.takeIf { report.observations >= MIN_OBSERVATIONS } ?: state.value.calibrationHorizon,
            lastRunMillis = clock(),
        )
        write(next)
    }

    @Synchronized
    fun apply(weights: Map<Pillar, Double>) = write(state.value.copy(applied = weights))

    /** Takes what the checked scores taught. Always relative to the base weights, so repeating it does not compound. */
    @Synchronized
    fun learn(report: PredictionReport) = write(
        state.value.copy(
            learned = report.lessons.filter { it.multiplier != 1.0 }.associate { it.pillar to it.multiplier },
            newsTrust = report.news.filter { it.multiplier != 1.0 }.associate { it.category to it.multiplier },
            record = report.record,
            recordDays = report.recordDays,
        ),
    )

    @Synchronized
    fun forget() = write(state.value.copy(learned = emptyMap(), newsTrust = emptyMap(), record = emptyMap(), recordDays = emptyMap()))

    @Synchronized
    fun setLearning(on: Boolean) = write(state.value.copy(learning = on))

    fun resetWeights() = apply(emptyMap())

    // ---- Storage ------------------------------------------------------------------------

    private fun write(t: StrengthTuning) {
        prefs.edit()
            .putString(APPLIED, encodeWeights(t.applied))
            .putString(SUGGESTED, encodeWeights(t.suggested))
            .putBoolean(BEAT, t.suggestionBeatShipped)
            .putString(CALIBRATION, encodeCalibration(t.calibration))
            .putInt(SESSIONS, t.calibrationSessions)
            .putString(UNIVERSE, t.calibrationUniverse)
            .putLong(LAST_RUN, t.lastRunMillis ?: 0L)
            .putString(LEARNED, encodeWeights(t.learned))
            .putBoolean(LEARNING, t.learning)
            .putString(NEWS_TRUST, encodeTrust(t.newsTrust))
            .putString(RECORD, encodeRecord(t.record))
            .putString(RECORD_DAYS, encodeDays(t.recordDays))
            .putString(CALIBRATION_HORIZON, t.calibrationHorizon.name)
            .apply()
        state.value = t
        t.switchOn()
    }

    private fun read(): StrengthTuning = StrengthTuning(
        applied = decodeWeights(prefs.getString(APPLIED, null)),
        suggested = decodeWeights(prefs.getString(SUGGESTED, null)),
        suggestionBeatShipped = prefs.getBoolean(BEAT, false),
        calibration = decodeCalibration(prefs.getString(CALIBRATION, null)),
        calibrationSessions = prefs.getInt(SESSIONS, 10),
        calibrationUniverse = prefs.getString(UNIVERSE, null),
        lastRunMillis = prefs.getLong(LAST_RUN, 0L).takeIf { it > 0 },
        learned = decodeWeights(prefs.getString(LEARNED, null)),
        learning = prefs.getBoolean(LEARNING, true),
        newsTrust = decodeTrust(prefs.getString(NEWS_TRUST, null)),
        record = decodeRecord(prefs.getString(RECORD, null)),
        recordDays = decodeDays(prefs.getString(RECORD_DAYS, null)),
        calibrationHorizon = Horizon.entries.firstOrNull { it.name == prefs.getString(CALIBRATION_HORIZON, null) } ?: Horizon.SWING,
    )

    private suspend fun <T> guard(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val APPLIED = "applied"
        private const val SUGGESTED = "suggested"
        private const val BEAT = "beat"
        private const val CALIBRATION = "calibration"
        private const val SESSIONS = "sessions"
        private const val UNIVERSE = "universe"
        private const val LAST_RUN = "last_run"
        private const val LEARNED = "learned"
        private const val LEARNING = "learning"
        private const val NEWS_TRUST = "news_trust"
        private const val RECORD = "record"
        private const val RECORD_DAYS = "record_days"
        private const val CALIBRATION_HORIZON = "calibration_horizon"
        private const val PARALLEL = 3

        /** [read] for each of [keys], [parallel] at a time, keeping what was done when the time ran out. */
        internal suspend fun <T : Any> readWithin(keys: List<String>, millis: Long, parallel: Int, read: suspend (String) -> T): Map<String, T> {
            val done = ConcurrentHashMap<String, T>()
            val gate = Semaphore(parallel)
            withTimeoutOrNull(millis) {
                coroutineScope {
                    keys.map { key ->
                        async {
                            gate.withPermit {
                                val value = read(key)
                                // A read cut short by the limit may have swallowed that and returned part.
                                ensureActive()
                                done[key] = value
                            }
                        }
                    }.awaitAll()
                }
            }
            return keys.mapNotNull { key -> done[key]?.let { key to it } }.toMap()
        }
        const val MAX_SYMBOLS = 100
        private const val MIN_OBSERVATIONS = 2_000

        /**
         * Switches on the applied and learned weights, without building the repository's
         * network dependencies. Called once at process start, so a background sweep scores
         * the way the screens do.
         */
        fun loadApplied(context: Context) {
            val prefs = context.applicationContext.getSharedPreferences("strength_backtest", Context.MODE_PRIVATE)
            StrengthTuning(
                applied = decodeWeights(prefs.getString(APPLIED, null)),
                learned = decodeWeights(prefs.getString(LEARNED, null)),
                learning = prefs.getBoolean(LEARNING, true),
                newsTrust = decodeTrust(prefs.getString(NEWS_TRUST, null)),
            ).switchOn()
        }

        fun encodeWeights(w: Map<Pillar, Double>): String =
            w.entries.joinToString(",") { (p, v) -> "${p.name}=${String.format(Locale.US, "%.2f", v)}" }

        fun decodeWeights(raw: String?): Map<Pillar, Double> =
            raw.orEmpty().split(',').mapNotNull { kv ->
                val parts = kv.split('=')
                if (parts.size != 2) return@mapNotNull null
                val p = runCatching { Pillar.valueOf(parts[0].trim()) }.getOrNull() ?: return@mapNotNull null
                val v = parts[1].trim().toDoubleOrNull()?.takeIf { it >= 0 } ?: return@mapNotNull null
                p to v
            }.toMap()

        fun encodeTrust(t: Map<Category, Double>): String =
            t.entries.joinToString(",") { (c, v) -> "${c.name}=${String.format(Locale.US, "%.2f", v)}" }

        fun decodeTrust(raw: String?): Map<Category, Double> = raw.orEmpty().split(',').mapNotNull { kv ->
            val c = Category.entries.firstOrNull { it.name == kv.substringBefore('=') } ?: return@mapNotNull null
            kv.substringAfter('=', "").toDoubleOrNull()?.let { c to it }
        }.toMap()

        fun encodeRecord(r: Map<Verdict, Pair<Int, Int>>): String =
            r.entries.joinToString(",") { (v, n) -> "${v.name}=${n.first}/${n.second}" }

        fun decodeRecord(raw: String?): Map<Verdict, Pair<Int, Int>> = raw.orEmpty().split(',').mapNotNull { kv ->
            val v = Verdict.entries.firstOrNull { it.name == kv.substringBefore('=') } ?: return@mapNotNull null
            val n = kv.substringAfter('=', "").split('/').mapNotNull { it.toIntOrNull() }
            if (n.size == 2) v to (n[0] to n[1]) else null
        }.toMap()

        fun encodeDays(d: Map<Verdict, Int>): String = d.entries.joinToString(",") { (v, n) -> "${v.name}=$n" }

        fun decodeDays(raw: String?): Map<Verdict, Int> = raw.orEmpty().split(',').mapNotNull { kv ->
            val v = Verdict.entries.firstOrNull { it.name == kv.substringBefore('=') } ?: return@mapNotNull null
            kv.substringAfter('=', "").toIntOrNull()?.let { v to it }
        }.toMap()

        fun encodeCalibration(c: List<CalibrationBucket>): String = c.joinToString("\n") { b ->
            listOf(b.from, b.to, b.count, b.mean ?: "", b.hitRate ?: "", b.excess ?: "").joinToString("|")
        }

        fun decodeCalibration(raw: String?): List<CalibrationBucket> = raw.orEmpty().lineSequence().mapNotNull { line ->
            val p = line.split('|')
            if (p.size != 6) return@mapNotNull null
            CalibrationBucket(
                from = p[0].toIntOrNull() ?: return@mapNotNull null,
                to = p[1].toIntOrNull() ?: return@mapNotNull null,
                count = p[2].toIntOrNull() ?: return@mapNotNull null,
                mean = p[3].toDoubleOrNull(),
                hitRate = p[4].toDoubleOrNull(),
                excess = p[5].toDoubleOrNull(),
            )
        }.toList()
    }
}
