package com.abhinavxt.newsforge.core.research

/**
 * What the rule scores read that Buy strength has no line for: last month's move, three-year
 * growth and a lower circuit close by. Everything else they say, a pillar already says.
 */
object ExtraReasons {
    fun of(scores: Map<Horizon, StockScore>): List<Factor> {
        fun from(horizon: Horizon, vararg labels: String) = scores[horizon]?.factors.orEmpty().filter { it.label in labels }
        return from(Horizon.SWING, "Momentum") +
            from(Horizon.LONG_TERM, "Sales growth", "Profit growth") +
            // Nearness to the upper circuit is a red flag already.
            from(Horizon.INTRADAY, "Circuit").filter { it.points < 0 && "lower circuit" in it.note }
    }
}
