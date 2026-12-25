package com.abhinavxt.newsforge.core.desk

import java.util.Locale

/**
 * The F&O order-block board: every F&O stock scanned for displacement and the order block that
 * launched it, ranked strongest first on each side. Scored by
 * [com.abhinavxt.newsforge.core.ta.BoardScore] from the reader's own Zerodha data.
 */
data class BoardSnapshot(
    val takenAtMillis: Long?,
    /** Built during the session; false is the last session's closing board. */
    val live: Boolean,
    val bullCount: Int,
    val choppyCount: Int,
    val bearCount: Int,
    val bull: List<BoardRow>,
    val bear: List<BoardRow>,
    /** Average move per sector, strongest first. */
    val sectors: List<SectorFlow>,
    /** Names the scan set out to cover; more than [total] when some could not be read. */
    val listed: Int = bullCount + choppyCount + bearCount,
) {
    val total: Int get() = bullCount + choppyCount + bearCount

    fun rows(side: BoardSide): List<BoardRow> = if (side == BoardSide.BULL) bull else bear

    /** Every ranked name, both sides. */
    val symbols: List<String> get() = (bull + bear).map { it.symbol }
}

enum class BoardSide(val label: String) {
    BULL("Bullish"),
    BEAR("Bearish"),
}

data class BoardRow(
    val side: BoardSide,
    val rank: Int,
    val symbol: String,
    /** 0–100: displacement, OI, volume, trend strength and proximity to the block. */
    val score: Int,
    val ltp: Double?,
    val changePercent: Double?,
    /** Price × futures OI: [OiRead.LONG_BUILDUP] and friends. */
    val oiRead: OiRead?,
    val orderBlockBottom: Double?,
    val orderBlockTop: Double?,
    /** Signed % from the last price to the nearest edge of the block; 0 inside it. */
    val orderBlockDistancePercent: Double?,
    /** Price is back at its live block and OI or a sweep says the side is defending it. */
    val reversal: Boolean,
    val trap: BoardTrap?,
    val volumeRatio: Double?,
    val adx: Double?,
    val moveAtr: Double?,
) {
    val hasOrderBlock: Boolean get() = orderBlockBottom != null && orderBlockTop != null

    /** Inside the zone, where the trade is. */
    val inZone: Boolean get() = orderBlockDistancePercent == 0.0

    /** Score as the five-dot conviction meter: 20 points a dot, rounded. */
    val conviction: Int get() = ((score + 10) / 20).coerceIn(0, 5)
}

/**
 * A liquidity sweep: a bar ran a resting level and closed back inside it.
 *
 * Above a high it traps breakout buyers and points down; below a low it traps breakdown
 * sellers and points up — [bullish] is the direction it points, not the level's side.
 */
data class BoardTrap(val bullish: Boolean, val level: String) {
    /** "PDL", "EQH" and so on. */
    val label: String get() = level.uppercase(Locale.US)
}

enum class OiRead(val label: String) {
    LONG_BUILDUP("Long build-up"),
    SHORT_BUILDUP("Short build-up"),
    SHORT_COVERING("Short covering"),
    LONG_UNWINDING("Long unwinding"),
}

data class SectorFlow(val name: String, val changePercent: Double, val count: Int?)

/** The board once came from TickerForge over the bridge; what it left in the desk log stays hidden. */
object Boards {

    const val KIND: String = "board"

    private val RETIRED_REQUEST = Regex("/board\\s+nf", RegexOption.IGNORE_CASE)

    fun isRetiredRequest(body: String): Boolean = RETIRED_REQUEST.matches(body.trim())
}
