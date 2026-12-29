package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.LocalDate

/** A scan hit as it was announced, kept to see how it played out. */
data class TrackedSignal(
    val symbol: String,
    val ruleId: String,
    val ruleName: String,
    val side: ScanSide,
    /** The session it fired in, as an epoch day. */
    val day: Long,
    val entry: Double,
)

/** One rule's live record: the forward version of [Backtest]. */
data class LiveRecord(
    val ruleId: String,
    val ruleName: String,
    val signals: Int,
    /** Horizon in sessions to (average %, share right), for horizons with data. */
    val byHorizon: Map<Int, Pair<Double, Double>>,
)

/**
 * Paper-tracks every scan hit the app announced, from the price it was announced at.
 *
 * The backtest asks how a rule did on history the reader never saw; this asks how the
 * signals the reader was actually shown went afterwards. Session-close (horizon 0) and
 * one, three and five sessions on.
 */
object SignalTracker {

    val HORIZONS = listOf(0, 1, 3, 5)
    const val MAX_KEPT = 400

    fun record(existing: List<TrackedSignal>, new: List<TrackedSignal>): List<TrackedSignal> {
        val keys = existing.map { key(it) }.toHashSet()
        return (existing + new.filter { keys.add(key(it)) }).takeLast(MAX_KEPT)
    }

    fun records(signals: List<TrackedSignal>, daily: Map<String, List<Candle>>): List<LiveRecord> =
        signals.groupBy { it.ruleId }.map { (ruleId, list) ->
            val returns = HashMap<Int, MutableList<Double>>()
            for (signal in list) {
                val bars = daily[signal.symbol] ?: continue
                val at = bars.indexOfFirst { dayOf(it) == signal.day }
                if (at < 0 || signal.entry <= 0) continue
                for (h in HORIZONS) {
                    val bar = bars.getOrNull(at + h) ?: continue
                    val move = (bar.close - signal.entry) / signal.entry * 100.0
                    returns.getOrPut(h) { ArrayList() } += if (signal.side == ScanSide.BEAR) -move else move
                }
            }
            LiveRecord(
                ruleId = ruleId,
                ruleName = list.first().ruleName,
                signals = list.size,
                byHorizon = returns.mapValues { (_, v) -> v.average() to v.count { it > 0 }.toDouble() / v.size },
            )
        }.sortedByDescending { it.signals }

    fun encode(signals: List<TrackedSignal>): String = signals.joinToString("\n") {
        listOf(it.symbol, it.ruleId, it.ruleName.replace('|', '/'), it.side.name, it.day, it.entry).joinToString("|")
    }

    fun decode(raw: String?): List<TrackedSignal> = SymbolRenames.unshadowed(raw.orEmpty().lineSequence().mapNotNull { line ->
        val f = line.split('|')
        if (f.size != 6) return@mapNotNull null
        SymbolRenames.isOld(f[0]) to TrackedSignal(
            symbol = SymbolRenames.current(f[0]),
            ruleId = f[1],
            ruleName = f[2],
            side = ScanSide.entries.firstOrNull { it.name == f[3] } ?: ScanSide.NEUTRAL,
            day = f[4].toLongOrNull() ?: return@mapNotNull null,
            entry = f[5].toDoubleOrNull() ?: return@mapNotNull null,
        )
    }.toList()) { Triple(it.symbol, it.ruleId, it.day) }

    fun fromHit(hit: ScanHit, day: LocalDate) = TrackedSignal(
        symbol = hit.symbol,
        ruleId = hit.rule.id,
        ruleName = hit.rule.name,
        side = hit.rule.side,
        day = day.toEpochDay(),
        entry = hit.close,
    )

    private fun key(s: TrackedSignal) = "${s.symbol}|${s.ruleId}|${s.day}"

    private fun dayOf(bar: Candle): Long =
        Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate().toEpochDay()
}
