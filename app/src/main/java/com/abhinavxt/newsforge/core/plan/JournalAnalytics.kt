package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.scan.LiveRecord
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** One step of the equity curve: after this trade closed, the running total. */
data class EquityPoint(val closedAtMillis: Long, val rupees: Double, val r: Double)

/** A slice of the closed trades: longs, shorts, one weekday. */
data class SliceStats(val label: String, val trades: Int, val winRate: Double, val averageR: Double, val rupees: Double)

/**
 * The reader's own fills next to what the app's paper record says the same setup did.
 *
 * A setup that works on paper and loses in the journal is an execution problem — late
 * entries, moved stops — and that is the most useful thing a journal can say.
 */
data class SetupComparison(
    val setup: String,
    val trades: Int,
    val yourWinRate: Double,
    val yourAverageR: Double,
    /** From the scan's tracked signals: share that went the rule's way after [horizon] sessions. */
    val paperHitRate: Double,
    val paperAveragePercent: Double,
    val paperSignals: Int,
    val horizon: Int,
)

data class JournalReport(
    val closed: Int,
    val wins: Int,
    val losses: Int,
    val winRate: Double,
    val averageWinR: Double?,
    val averageLossR: Double?,
    /** Mean R per trade: what one more trade is worth, on this record. */
    val expectancyR: Double,
    /** Gross won over gross lost, in rupees. Null with no losses yet. */
    val profitFactor: Double?,
    val totalRupees: Double,
    /** Deepest fall of the rupee equity curve from a high, as a positive number. */
    val maxDrawdownRupees: Double,
    val longestWinStreak: Int,
    val longestLossStreak: Int,
    /** Signed: +3 is three wins running now, -2 two losses. */
    val currentStreak: Int,
    val averageHoldHours: Double?,
    val curve: List<EquityPoint>,
    val bySide: List<SliceStats>,
    val byWeekday: List<SliceStats>,
    val byMistake: List<SliceStats> = emptyList(),
)

object JournalAnalytics {

    fun report(entries: List<JournalEntry>, zone: ZoneId = ZoneId.of("Asia/Kolkata")): JournalReport? {
        val closed = entries
            .filter { !it.open && it.rMultiple != null }
            .sortedBy { it.closedAtMillis ?: it.openedAtMillis }
        if (closed.isEmpty()) return null
        val rs = closed.map { it.rMultiple!! }
        val wins = rs.filter { it > 0 }
        val losses = rs.filter { it < 0 }
        val rupees = closed.map { it.profitRupees ?: 0.0 }
        val grossWin = rupees.filter { it > 0 }.sum()
        val grossLoss = -rupees.filter { it < 0 }.sum()

        var runR = 0.0
        var runRupees = 0.0
        var peak = 0.0
        var drawdown = 0.0
        val curve = closed.mapIndexed { i, e ->
            runR += rs[i]
            runRupees += rupees[i]
            peak = maxOf(peak, runRupees)
            drawdown = maxOf(drawdown, peak - runRupees)
            EquityPoint(e.closedAtMillis ?: e.openedAtMillis, runRupees, runR)
        }

        var bestWin = 0
        var bestLoss = 0
        var streak = 0
        for (r in rs) {
            streak = when {
                r > 0 -> if (streak > 0) streak + 1 else 1
                r < 0 -> if (streak < 0) streak - 1 else -1
                else -> 0
            }
            bestWin = maxOf(bestWin, streak)
            bestLoss = maxOf(bestLoss, -streak)
        }

        val holds = closed.mapNotNull { e -> e.closedAtMillis?.let { (it - e.openedAtMillis) / 3_600_000.0 } }
            .filter { it >= 0 }

        return JournalReport(
            closed = closed.size,
            wins = wins.size,
            losses = losses.size,
            winRate = wins.size.toDouble() / closed.size,
            averageWinR = wins.takeIf { it.isNotEmpty() }?.average(),
            averageLossR = losses.takeIf { it.isNotEmpty() }?.average(),
            expectancyR = rs.average(),
            profitFactor = if (grossLoss > 0) grossWin / grossLoss else null,
            totalRupees = rupees.sum(),
            maxDrawdownRupees = drawdown,
            longestWinStreak = bestWin,
            longestLossStreak = bestLoss,
            currentStreak = streak,
            averageHoldHours = holds.takeIf { it.isNotEmpty() }?.average(),
            curve = curve,
            bySide = listOf(true, false).mapNotNull { long ->
                slice(if (long) "Long" else "Short", closed.filter { it.long == long })
            },
            byWeekday = DayOfWeek.entries.mapNotNull { day ->
                slice(
                    day.getDisplayName(java.time.format.TextStyle.SHORT, Locale.US),
                    closed.filter { Instant.ofEpochMilli(it.openedAtMillis).atZone(zone).dayOfWeek == day },
                )
            },
            byMistake = Mistake.cost(closed),
        )
    }

    /**
     * Pairs each journal setup with the scan of the same name, where there is one, and that
     * scan's paper record at [horizon] sessions.
     */
    fun compare(stats: List<SetupStats>, records: List<LiveRecord>, horizon: Int = 5): List<SetupComparison> {
        val byName = records.associateBy { norm(it.ruleName) }
        return stats.mapNotNull { s ->
            val record = byName[norm(s.setup)] ?: return@mapNotNull null
            val (avg, hit) = record.byHorizon[horizon] ?: record.byHorizon.maxByOrNull { it.key }?.value ?: return@mapNotNull null
            SetupComparison(
                setup = s.setup,
                trades = s.trades,
                yourWinRate = s.winRate,
                yourAverageR = s.averageR,
                paperHitRate = hit,
                paperAveragePercent = avg,
                paperSignals = record.signals,
                horizon = if (record.byHorizon.containsKey(horizon)) horizon else record.byHorizon.keys.max(),
            )
        }
    }

    internal fun slice(label: String, trades: List<JournalEntry>): SliceStats? {
        if (trades.isEmpty()) return null
        val rs = trades.mapNotNull { it.rMultiple }
        if (rs.isEmpty()) return null
        return SliceStats(
            label = label,
            trades = trades.size,
            winRate = rs.count { it > 0 }.toDouble() / rs.size,
            averageR = rs.average(),
            rupees = trades.sumOf { it.profitRupees ?: 0.0 },
        )
    }

    private fun norm(s: String) = s.lowercase(Locale.US).filter { it.isLetterOrDigit() }
}
