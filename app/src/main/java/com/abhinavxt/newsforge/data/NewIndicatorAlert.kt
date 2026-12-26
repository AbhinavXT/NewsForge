package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.IndicatorAlert
import com.abhinavxt.newsforge.core.scan.IndicatorAlerts
import com.abhinavxt.newsforge.core.ta.Timeframe
import java.util.Locale

/** What [formula] says now on [frame] bars; [daily] carries today's live price. */
fun indicatorHolds(formula: String, frame: Timeframe, daily: List<Candle>, five: List<Candle>, one: List<Candle>, now: Long): Boolean? =
    if (frame != Timeframe.DAY) IndicatorAlerts.holds(formula, IndicatorAlerts.finishedBars(if (frame.source == CandleInterval.MINUTE) one else five, frame, now))
    else IndicatorAlerts.holds(formula, daily, if (IndicatorAlerts.needsAgreement(formula)) IndicatorAlerts.agreement(five, daily) else emptyMap())

/** The alert to store, or why it cannot be one. Its first state is today's, so it rings on the next change. */
fun newIndicatorAlert(
    symbol: String,
    label: String,
    formula: String,
    repeat: Boolean,
    frame: Timeframe,
    daily: List<Candle>,
    five: List<Candle>,
    one: List<Candle>,
    now: Long,
): Result<IndicatorAlert> {
    val parsed = when (val read = Formula.parse(formula)) {
        is Formula.Parsed.Ok -> read
        is Formula.Parsed.Error -> return Result.failure(IllegalArgumentException(read.message))
    }
    IndicatorAlerts.problem(parsed.query, frame)?.let { return Result.failure(IllegalArgumentException(it)) }
    val canonical = Formula.format(parsed.query)
    val intraday = frame != Timeframe.DAY
    val finished = if (intraday) IndicatorAlerts.finishedBars(if (frame.source == CandleInterval.MINUTE) one else five, frame, now) else emptyList()
    return Result.success(
        IndicatorAlert(
            id = "ind-$now",
            symbol = symbol,
            // Unnamed, it reads back as typed: `price < 699`, not `close < 699`. Too long to keep
            // whole, it takes the formula: a cut-off text would pass for a name.
            label = label.trim().ifBlank { formula.trim().lowercase(Locale.ROOT).takeIf { it.length <= 60 } ?: canonical }.take(60),
            formula = canonical,
            repeat = repeat,
            // Unknown until the shorter bars arrive; a plain daily alert starts from "no".
            lastHeld = indicatorHolds(canonical, frame, daily, five, one, now)
                ?: if (intraday || IndicatorAlerts.needsAgreement(canonical)) null else false,
            frame = frame,
            lastBarMillis = finished.lastOrNull()?.openTimeMillis,
        ),
    )
}
