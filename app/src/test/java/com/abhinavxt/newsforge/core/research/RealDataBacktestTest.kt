package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * The backtest on real bars, for tuning the scorer by hand. Skipped unless
 * BACKTEST_CSV names a file of `symbol,openMillis,open,high,low,close,volume` lines.
 *
 *   BACKTEST_CSV=/path/bars.csv ./gradlew :app:testDebugUnitTest --tests '*RealDataBacktestTest*' -i
 */
class RealDataBacktestTest {

    @Test
    fun `report on real bars`() {
        val path = System.getenv("BACKTEST_CSV")
        assumeTrue(path != null && File(path).exists())
        val series = File(path!!).readLines().mapNotNull { line ->
            val p = line.split(',')
            if (p.size != 7) return@mapNotNull null
            p[0] to Candle(p[1].toLong(), p[2].toDouble(), p[3].toDouble(), p[4].toDouble(), p[5].toDouble(), p[6].toDouble())
        }.groupBy({ it.first }, { it.second })
        val sectors = series.keys.mapNotNull { s -> SeedSymbols.SECTORS.sectorOf(s)?.let { s to it } }.toMap()
        val hold = System.getenv("BACKTEST_HOLD")?.toIntOrNull() ?: 10
        val weights = System.getenv("BACKTEST_WEIGHTS")?.split(',')?.associate { kv ->
            val (k, v) = kv.split('=')
            Pillar.valueOf(k.trim()) to v.trim().toDouble()
        }
        val brief = System.getenv("BACKTEST_BRIEF") != null
        for (horizon in listOf(Horizon.SWING)) {
            val r = StrengthBacktest.run(series, BacktestConfig(horizon = horizon, sectors = sectors, holdSessions = hold, weights = weights))
            if (brief) {
                println("BRIEF ic=" + r.ic.joinToString { "%d:%.4f(%.1f)".format(it.horizon, it.mean, it.tStat) } +
                    " q5-q1=" + r.quintiles.last().excess.zip(r.quintiles.first().excess).joinToString { (a, b) -> "%.2f".format((a ?: 0.0) - (b ?: 0.0)) } +
                    " top=" + "%.1f".format(r.portfolio?.totalReturn) + " all=" + "%.1f".format(r.benchmark?.totalReturn) +
                    " halves=" + r.halves.joinToString { "%.4f".format(it.ic) })
                continue
            }
            println(render(r))
        }
    }

    private fun f(v: Double?) = v?.let { String.format(Locale.US, "%+.2f", it) } ?: "  —  "

    private fun render(r: BacktestReport): String = buildString {
        val h = r.mainHorizon
        appendLine("== ${r.config.horizon} hold ${r.config.holdSessions}: ${r.symbols} stocks, ${r.observations} scores, ${r.firstDay}..${r.lastDay}, coverage %.2f".format(r.coverage))
        appendLine(r.summary)
        appendLine("-- bands (mean / hit / excess at 1,5,10,20)")
        (r.bands + r.all).forEach { b ->
            appendLine("%-14s n=%6d  %s".format(b.label, b.count, StrengthBacktest.HORIZONS.indices.joinToString("  ") { i -> "${f(b.mean[i])}/${b.hitRate[i]?.let { "%.0f%%".format(it * 100) } ?: "—"}/${f(b.excess[i])}" }))
        }
        appendLine("-- quintiles excess")
        r.quintiles.forEach { q -> appendLine("%-14s n=%6d  %s".format(q.label, q.count, q.excess.joinToString("  ") { f(it) })) }
        appendLine("-- IC"); r.ic.forEach { appendLine("h=%2d ic=%.4f pos=%.2f t=%.2f days=%d".format(it.horizon, it.mean, it.positiveShare, it.tStat, it.days)) }
        appendLine("-- pillar IC @ ${StrengthBacktest.HORIZONS[h]}"); r.pillarIc.forEach { appendLine("%-10s ic=%.4f t=%.2f".format(it.label, it.mean, it.tStat)) }
        appendLine("-- rules (for excess / against excess / spread)")
        r.rules.forEach { appendLine("%-34s for n=%5d %s  against n=%5d %s  spread %s".format(it.label, it.forCount, f(it.forExcess), it.againstCount, f(it.againstExcess), f(it.spread))) }
        appendLine("-- calibration"); r.calibration.forEach { appendLine("%3d-%3d n=%5d mean %s hit %.0f%% excess %s".format(it.from, it.to, it.count, f(it.mean), (it.hitRate ?: 0.0) * 100, f(it.excess))) }
        fun p(label: String, s: PortfolioStats?) = s?.let {
            appendLine("%-10s total %s cagr %s dd %s sharpe %s hit %s exposure %.2f turnover %.2f".format(label, f(it.totalReturn), f(it.cagr), f(it.maxDrawdown), f(it.sharpe), it.pickHitRate?.let { x -> "%.2f".format(x) }, it.exposure, it.turnover))
        }
        p("top", r.portfolio); p("all", r.benchmark); p("bottom", r.weakest)
        val t = r.tradeStats
        appendLine("trades ${t.trades} win ${t.winRate} pf ${t.profitFactor} exp ${t.expectancy} avgWin ${t.averageWin} avgLoss ${t.averageLoss} hold ${t.averageSessions}")
        appendLine("exits " + r.trades.groupingBy { it.reason }.eachCount())
        r.halves.forEach { appendLine("${it.label}: ic ${it.ic} spread ${it.spread} days ${it.days}") }
        r.tuned?.let { appendLine("tuned ${it.weights} isIC ${it.inSampleIc} oos shipped ${it.outOfSampleIcShipped} tuned ${it.outOfSampleIcTuned}") }
    }
}
