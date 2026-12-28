package com.abhinavxt.newsforge.ui.chart

import com.abhinavxt.newsforge.core.quote.CandleInterval

/**
 * How much history the chart is showing.
 *
 * Range and bar size are chosen together rather than separately, because only some pairs
 * make sense: a year of one-minute bars is ninety thousand rows nobody will scroll, and a
 * day of daily bars is one candle. Binding them into a single choice means the screen
 * offers five buttons instead of two controls that can be set to nonsense.
 */
enum class ChartRange(
    val label: String,
    val interval: CandleInterval,
    val windowMillis: Long,
    /** What a screen reader says for [label]. */
    val spoken: String,
    /** Drawn in weekly bars from the long history, which is read only when the range is chosen. */
    val weekly: Boolean = false,
) {
    /**
     * Two days rather than one, so a Monday morning still has Friday behind it to read
     * against. A chart that opens empty because the session has not started yet is worse
     * than one showing the last session that did.
     */
    TODAY("1D", CandleInterval.FIVE_MINUTE, 2 * DAY_MS, "1 day"),
    MONTH("1M", CandleInterval.DAY, 31 * DAY_MS, "1 month"),
    QUARTER("3M", CandleInterval.DAY, 92 * DAY_MS, "3 months"),
    HALF_YEAR("6M", CandleInterval.DAY, 183 * DAY_MS, "6 months"),
    YEAR("1Y", CandleInterval.DAY, 365 * DAY_MS, "1 year"),
    THREE_YEARS("3Y", CandleInterval.DAY, 1_096 * DAY_MS, "3 years", weekly = true),
    FIVE_YEARS("5Y", CandleInterval.DAY, 1_827 * DAY_MS, "5 years", weekly = true);

    companion object {
        /**
         * Daily first, and the default.
         *
         * A month of daily bars is the range that answers the question a news reader
         * actually arrived with — "has this been moving?" — without needing a zoom.
         */
        val Default = MONTH
    }
}

private const val DAY_MS = 24L * 60 * 60 * 1000
