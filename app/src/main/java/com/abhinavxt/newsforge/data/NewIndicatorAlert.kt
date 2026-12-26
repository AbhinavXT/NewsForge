package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.scan.EventGaps
import com.abhinavxt.newsforge.core.scan.EventLookup
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.IndicatorAlert
import com.abhinavxt.newsforge.core.scan.IndicatorAlerts
import com.abhinavxt.newsforge.core.ta.Timeframe
import java.util.Locale

/** What [formula] says now on [frame] bars; [daily] carries today's live price. Null too when one of [symbol]'s [events] hides it. */
fun indicatorHolds(
    symbol: String,
    formula: String,
    frame: Timeframe,
    daily: List<Candle>,
    five: List<Candle>,
    one: List<Candle>,
    now: Long,
    events: EventLookup?,
): Boolean? {
    val intraday = frame != Timeframe.DAY
    val bars = if (intraday) IndicatorAlerts.finishedBars(if (frame.source == CandleInterval.MINUTE) one else five, frame, now) else daily
    val facts = if (!intraday && IndicatorAlerts.needsAgreement(formula)) IndicatorAlerts.agreement(five, daily) else emptyMap()
    return IndicatorAlerts.holds(formula, bars, facts, EventGaps.of(symbol, bars, events).known.keys)
}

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
    events: EventLookup? = null,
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
            // Unknown until the shorter bars arrive; a plain daily alert, or one a bonus hides, starts from "no".
            lastHeld = indicatorHolds(symbol, canonical, frame, daily, five, one, now, events)
                ?: if (intraday || IndicatorAlerts.needsAgreement(canonical)) null else false,
            frame = frame,
            lastBarMillis = finished.lastOrNull()?.openTimeMillis,
        ),
    )
}
