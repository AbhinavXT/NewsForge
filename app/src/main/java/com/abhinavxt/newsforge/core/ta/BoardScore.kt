package com.abhinavxt.newsforge.core.ta

import com.abhinavxt.newsforge.core.desk.BoardRow
import com.abhinavxt.newsforge.core.desk.BoardSide
import com.abhinavxt.newsforge.core.desk.BoardSnapshot
import com.abhinavxt.newsforge.core.desk.BoardTrap
import com.abhinavxt.newsforge.core.desk.OiRead
import com.abhinavxt.newsforge.core.desk.SectorFlow
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.round

/** Which five-minute bars the board needs, and when the stored ones will do. */
object BoardBars {

    /** Calendar days asked for: about five sessions across a weekend and a holiday. */
    const val WINDOW_DAYS = 9L
    const val SESSIONS = 5

    /**
     * How many days back to ask the broker for; null when [bars] already cover the last session.
     * [fetchedAtMillis] is when they were last asked for, null if not known: a bar asked for before
     * the close may still have been forming.
     */
    fun daysToFetch(bars: List<Candle>, nowMillis: Long, fetchedAtMillis: Long?): Int? {
        if (bars.map { dayOf(it.openTimeMillis) }.distinct().size < SESSIONS - 1) return WINDOW_DAYS.toInt()
        val newest = bars.last().openTimeMillis
        val closed = MarketClock.phase(nowMillis) != MarketPhase.OPEN
        if (closed && fetchedAtMillis != null && fetchedAtMillis >= MarketClock.lastCloseMillis(nowMillis)) return null
        return (ChronoUnit.DAYS.between(dayOf(newest), dayOf(nowMillis)) + 1).coerceAtMost(WINDOW_DAYS).toInt()
    }

    /** The last session's close against the one before it, in per cent; null without two sessions. */
    fun dayChangePercent(bars: List<Candle>): Double? {
        val last = bars.lastOrNull() ?: return null
        val day = dayOf(last.openTimeMillis)
        val previous = bars.lastOrNull { dayOf(it.openTimeMillis) < day }?.close?.takeIf { it > 0 } ?: return null
        return (last.close - previous) / previous * 100
    }

    fun lastSessions(bars: List<Candle>): List<Candle> {
        val first = bars.map { dayOf(it.openTimeMillis) }.distinct().takeLast(SESSIONS).firstOrNull() ?: return bars
        return bars.dropWhile { dayOf(it.openTimeMillis) < first }
    }

    private fun dayOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()
}

/**
 * The board's score, side choice and ranking — TickerForge's `board.py`, ported with its
 * constants and weights. Zones and sweeps come from [OrderBlocks].
 *
 * Unknown open interest stays unknown: it earns [OI_UNKNOWN] in the score and shows no read.
 */
object BoardScore {

    const val ADX_LEN = 14
    const val ADX_CHOPPY = 18.0
    const val ADX_FULL = 40.0
    const val VOL_LEN = 20
    const val VOL_FULL = 3.0
    const val MOVE_FULL_ATR = 3.0
    const val OB_NEAR_ATR = 3.0
    const val REVERSAL_OI_MIN = 0.6
    const val OI_UNKNOWN = 0.3
    const val TOP_N = 20

    private const val W_MOVE = 30
    private const val W_OI = 20
    private const val W_VOLUME = 15
    private const val W_ADX = 15
    private const val W_PROXIMITY = 20

    /** One scanned name; [row] is null when it is choppy and on neither side. */
    data class Scored(val symbol: String, val changePercent: Double?, val row: BoardRow?)

    data class Proximity(val credit: Double, val distanceAtr: Double?, val distancePercent: Double?)

    fun oiRead(changePercent: Double?, oiChangePercent: Double?): OiRead? {
        if (changePercent == null || oiChangePercent == null) return null
        return if (changePercent >= 0) {
            if (oiChangePercent >= 0) OiRead.LONG_BUILDUP else OiRead.SHORT_COVERING
        } else {
            if (oiChangePercent >= 0) OiRead.SHORT_BUILDUP else OiRead.LONG_UNWINDING
        }
    }

    /** How an open-interest read supports a side, 0 to 1. */
    private fun support(side: BoardSide, read: OiRead): Double {
        val bull = side == BoardSide.BULL
        return when (read) {
            OiRead.LONG_BUILDUP -> if (bull) 1.0 else 0.0
            OiRead.SHORT_COVERING -> if (bull) 0.6 else 0.1
            OiRead.LONG_UNWINDING -> if (bull) 0.1 else 0.6
            OiRead.SHORT_BUILDUP -> if (bull) 0.0 else 1.0
        }
    }

    /** The last bar's volume against the average of the [VOL_LEN] before it. */
    fun volumeRatio(bars: List<Candle>): Double? {
        if (bars.size < VOL_LEN + 1) return null
        val average = bars.subList(bars.size - VOL_LEN - 1, bars.size - 1).sumOf { it.volume } / VOL_LEN
        return if (average > 0) bars.last().volume / average else null
    }

    /** Full credit inside the zone, fading to none [OB_NEAR_ATR] ATRs away. */
    fun proximity(price: Double, block: OrderBlock?, atr: Double?): Proximity {
        if (block == null || atr == null || atr <= 0) return Proximity(0.0, null, null)
        if (price in block.bottom..block.top) return Proximity(1.0, 0.0, 0.0)
        val edge = if (price > block.top) block.top else block.bottom
        val distance = abs(price - edge) / atr
        return Proximity((1 - distance / OB_NEAR_ATR).coerceAtLeast(0.0), distance, (edge - price) / price * 100)
    }

    /** 0–100 for [side]; zero outright when ADX says choppy or is unknown. */
    fun score(side: BoardSide, moveAtr: Double?, oi: OiRead?, volumeRatio: Double?, adx: Double?, proximity: Double): Int {
        if (adx == null || adx < ADX_CHOPPY) return 0
        val total = W_MOVE * ((moveAtr ?: 0.0) / MOVE_FULL_ATR).coerceAtMost(1.0) +
            W_OI * (oi?.let { support(side, it) } ?: OI_UNKNOWN) +
            W_VOLUME * (((volumeRatio ?: 0.0) - 1) / (VOL_FULL - 1)).coerceIn(0.0, 1.0) +
            W_ADX * ((adx - ADX_CHOPPY) / (ADX_FULL - ADX_CHOPPY)).coerceIn(0.0, 1.0) +
            W_PROXIMITY * proximity.coerceIn(0.0, 1.0)
        // Half-to-even, as the original rounds.
        return round(total / (W_MOVE + W_OI + W_VOLUME + W_ADX + W_PROXIMITY) * 100).toInt()
    }

    /** Price back at its live block, with open interest or a recent sweep saying the side is defending it. */
    fun reversal(side: BoardSide, block: OrderBlock?, distanceAtr: Double?, oi: OiRead?, traps: List<LiquidityTrap>, bars: Int): Boolean {
        if (block == null || distanceAtr == null || distanceAtr > OrderBlocks.REVERSAL_NEAR_ATR) return false
        if (oi != null && support(side, oi) >= REVERSAL_OI_MIN) return true
        val bullish = side == BoardSide.BULL
        return traps.any { it.bullish == bullish && it.index >= bars - OrderBlocks.TRAP_RECENT }
    }

    fun analyze(symbol: String, bars: List<Candle>, ltp: Double, changePercent: Double?, oiChangePercent: Double?): Scored {
        val choppy = Scored(symbol, changePercent, null)
        val zones = OrderBlocks.analyze(bars, ltp) ?: return choppy
        val adx = ChartStudies.dmi(StudyContext(bars, intraday = true), ADX_LEN, ADX_LEN).third.lastOrNull { !it.isNaN() }
        if (adx == null || adx < ADX_CHOPPY) return choppy
        val volume = volumeRatio(bars)
        val oi = oiRead(changePercent, oiChangePercent)

        val (bull, bear) = BoardSide.entries.map { side ->
            val block = if (side == BoardSide.BULL) zones.bullishBlock else zones.bearishBlock
            val near = proximity(ltp, block, zones.atr)
            var score = score(side, block?.moveAtr, oi, volume, adx, near.credit)
            // A side with no live order block has nothing to trade back into.
            if (block == null) score = round(score * 0.5).toInt()
            val distanceAtr = near.distanceAtr?.let(::cents)
            BoardRow(
                side = side,
                rank = 0,
                symbol = symbol,
                score = score,
                ltp = ltp,
                changePercent = changePercent,
                oiRead = oi,
                orderBlockBottom = block?.bottom,
                orderBlockTop = block?.top,
                orderBlockDistancePercent = near.distancePercent?.let(::cents),
                reversal = reversal(side, block, distanceAtr, oi, zones.traps, bars.size),
                trap = zones.recentTrap?.let { BoardTrap(it.bullish, it.kind.name) },
                volumeRatio = volume,
                adx = adx,
                moveAtr = block?.moveAtr,
            )
        }
        // A tie goes to the day's direction.
        val bearWins = bear.score > bull.score || bear.score == bull.score && changePercent != null && changePercent < 0
        return Scored(symbol, changePercent, if (bearWins) bear else bull)
    }

    private fun cents(v: Double): Double = round(v * 100) / 100

    fun rank(scored: List<Scored>, side: BoardSide, top: Int = TOP_N): List<BoardRow> =
        scored.mapNotNull { it.row }.filter { it.side == side }
            .sortedWith(compareByDescending<BoardRow> { it.score }.thenByDescending { abs(it.changePercent ?: 0.0) })
            .take(top)
            .mapIndexed { i, row -> row.copy(rank = i + 1) }

    /** Average move per sector, strongest first. */
    fun sectorFlow(scored: List<Scored>, sectorOf: (String) -> String?): List<SectorFlow> =
        scored.filter { it.changePercent != null }
            .groupBy({ sectorOf(it.symbol) ?: "Unclassified" }, { it.changePercent!! })
            .map { (name, moves) -> SectorFlow(name, cents(moves.average()), moves.size) }
            .sortedByDescending { it.changePercent }

    fun snapshot(
        scored: List<Scored>,
        takenAtMillis: Long,
        live: Boolean,
        sectorOf: (String) -> String?,
        top: Int = TOP_N,
        listed: Int = scored.size,
    ) =
        BoardSnapshot(
            takenAtMillis = takenAtMillis,
            live = live,
            bullCount = scored.count { it.row?.side == BoardSide.BULL },
            choppyCount = scored.count { it.row == null },
            bearCount = scored.count { it.row?.side == BoardSide.BEAR },
            bull = rank(scored, BoardSide.BULL, top),
            bear = rank(scored, BoardSide.BEAR, top),
            sectors = sectorFlow(scored, sectorOf),
            listed = listed,
        )
}
