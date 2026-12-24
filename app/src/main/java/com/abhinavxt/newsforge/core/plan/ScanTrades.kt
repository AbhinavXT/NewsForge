package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.scan.ScanDigest
import com.abhinavxt.newsforge.core.scan.ScanHit
import com.abhinavxt.newsforge.core.scan.ScanSide
import com.abhinavxt.newsforge.core.ta.Studies
import kotlin.random.Random

/**
 * Turns the close's scan hits into paper orders for the next open, so a scan is judged by
 * what it would have earned after charges rather than by how often it was right.
 *
 * Every trade is the same size with the same exit, a stop trailing two average ranges behind,
 * so the difference between two scans is the scans. Bearish hits are left out: shares cannot
 * be sold short overnight in the cash market.
 */
object ScanTrades {
    const val POSITION = 25_000.0
    const val MAX_A_DAY = 10
    private const val STOP_RANGES = 2

    fun orders(hits: List<ScanHit>, bars: Map<String, List<Candle>>, held: List<PaperTrade>, cash: Double, nowMillis: Long): List<PaperTrade> {
        val busy = held.filter { it.open }.map { it.symbol to it.setup }.toSet()
        // The digest runs again when its notification could not be posted, and must not open ten more.
        val today = ScanDigest.dayOf(nowMillis)
        val left = (MAX_A_DAY - held.count { it.pending && ScanDigest.dayOf(it.openedAtMillis) == today }).coerceAtLeast(0)
        var free = cash
        return hits.filter { it.fresh && it.rule.side == ScanSide.BULL && (it.symbol to it.rule.name) !in busy }
            .distinctBy { it.symbol to it.rule.name }
            // Drawn at random when there are more than fit: alphabetical would test the A stocks.
            .shuffled(Random(nowMillis))
            .mapNotNull { hit ->
                val range = bars[hit.symbol]?.let { Studies.atr(it).lastOrNull() } ?: return@mapNotNull null
                val shares = (POSITION / hit.close).toInt()
                val stop = hit.close - STOP_RANGES * range
                if (shares < 1 || stop <= 0 || shares * hit.close > free) return@mapNotNull null
                free -= shares * hit.close
                PaperTrade(
                    id = 0, symbol = hit.symbol, long = true, quantity = shares, entry = hit.close, stop = stop, target = null,
                    openedAtMillis = nowMillis, setup = hit.rule.name, pending = true, trail = STOP_RANGES * range,
                )
            }
            .take(left)
            .mapIndexed { i, t -> t.copy(id = nowMillis + i) }
    }
}
