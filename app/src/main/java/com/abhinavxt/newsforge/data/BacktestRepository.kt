package com.abhinavxt.newsforge.data

import android.content.Context
import com.abhinavxt.newsforge.core.research.BacktestConfig
import com.abhinavxt.newsforge.core.research.BacktestReport
import com.abhinavxt.newsforge.core.research.BuyStrengthScorer
import com.abhinavxt.newsforge.core.research.CalibrationBucket
import com.abhinavxt.newsforge.core.research.Pillar
import com.abhinavxt.newsforge.core.research.StrengthBacktest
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
import java.util.Locale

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
    val lastRunMillis: Long? = null,
) {
    /** The historical record of scores near [score], when the last backtest has one worth quoting. */
    fun near(score: Int): CalibrationBucket? =
        calibration.firstOrNull { score in it.from..it.to }?.takeIf { it.count >= MIN_BUCKET }

    companion object {
        const val MIN_BUCKET = 40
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
        BuyStrengthScorer.activeWeights = state.value.applied.takeIf { it.isNotEmpty() }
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
        val symbols = when (val index = universe.index) {
            null -> news.watchlist().first()
            else -> guard { market.members(index) }.orEmpty()
        }.map { it.trim().uppercase(Locale.US) }.filter { it.isNotEmpty() }.distinct().take(MAX_SYMBOLS)
        if (symbols.isEmpty()) throw IllegalStateException(if (universe.index == null) "You follow no companies yet." else "NSE did not send the index's members.")

        val gate = Semaphore(PARALLEL)
        var fetched = 0
        progress(Phase.BARS, 0, symbols.size)
        val series = symbols.map { s ->
            async {
                val bars = gate.withPermit { guard { candles.deepDailyBars(s) }.orEmpty() }
                synchronized(this@BacktestRepository) { fetched++ }
                progress(Phase.BARS, fetched, symbols.size)
                s to bars
            }
        }.awaitAll().filter { it.second.isNotEmpty() }.toMap()

        val sectors = symbols.mapNotNull { s -> SeedSymbols.SECTORS.sectorOf(s)?.let { s to it } }.toMap()
        val job = currentCoroutineContext().job
        val report = withContext(Dispatchers.Default) {
            StrengthBacktest.run(series, config.copy(sectors = sectors)) { done, total ->
                if (!job.isActive) throw CancellationException("backtest cancelled")
                progress(Phase.SCORING, done, total)
            }
        }
        save(report, universe)
        report
    }

    /** Keeps the calibration and the suggested weights; leaves the applied ones alone. */
    private fun save(report: BacktestReport, universe: ScanUniverse) {
        val next = state.value.copy(
            suggested = report.tuned?.weights.orEmpty(),
            suggestionBeatShipped = report.tuned?.improves == true,
            calibration = report.calibration.takeIf { report.observations >= MIN_OBSERVATIONS } ?: state.value.calibration,
            calibrationSessions = StrengthBacktest.HORIZONS[report.mainHorizon],
            calibrationUniverse = universe.label,
            lastRunMillis = clock(),
        )
        write(next)
    }

    fun apply(weights: Map<Pillar, Double>) {
        write(state.value.copy(applied = weights))
        BuyStrengthScorer.activeWeights = weights.takeIf { it.isNotEmpty() }
    }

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
            .apply()
        state.value = t
    }

    private fun read(): StrengthTuning = StrengthTuning(
        applied = decodeWeights(prefs.getString(APPLIED, null)),
        suggested = decodeWeights(prefs.getString(SUGGESTED, null)),
        suggestionBeatShipped = prefs.getBoolean(BEAT, false),
        calibration = decodeCalibration(prefs.getString(CALIBRATION, null)),
        calibrationSessions = prefs.getInt(SESSIONS, 10),
        calibrationUniverse = prefs.getString(UNIVERSE, null),
        lastRunMillis = prefs.getLong(LAST_RUN, 0L).takeIf { it > 0 },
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
        private const val PARALLEL = 3
        const val MAX_SYMBOLS = 100
        private const val MIN_OBSERVATIONS = 2_000

        /**
         * Switches on the weights the reader applied, without building the repository's
         * network dependencies. Called once at process start, so a background sweep scores
         * the way the screens do.
         */
        fun loadApplied(context: Context) {
            val raw = context.applicationContext.getSharedPreferences("strength_backtest", Context.MODE_PRIVATE).getString(APPLIED, null)
            BuyStrengthScorer.activeWeights = decodeWeights(raw).takeIf { it.isNotEmpty() }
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
