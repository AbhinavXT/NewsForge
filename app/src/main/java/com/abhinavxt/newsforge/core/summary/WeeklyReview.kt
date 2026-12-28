package com.abhinavxt.newsforge.core.summary

import com.abhinavxt.newsforge.core.ipo.IpoBoard
import com.abhinavxt.newsforge.core.ipo.IpoListing
import com.abhinavxt.newsforge.core.notify.AlertSettings
import com.abhinavxt.newsforge.core.notify.AlertType
import com.abhinavxt.newsforge.core.notify.NotificationPolicy
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CorporateActions
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ResultsDays
import com.abhinavxt.newsforge.core.scan.ResultsMeeting
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln

/** An alert that rang, as the log keeps it. */
data class RungAlert(val at: Long, val type: AlertType, val symbols: List<String>, val title: String)

/**
 * [percent] is the week's last close over the close of the week before. [partial] means there
 * was no such close, and the move is from the first one held inside the week, on [from].
 */
data class WeekMove(val symbol: String, val percent: Double, val from: LocalDate, val partial: Boolean = false)

/** The stocks held, weighed by their value going into the week. [leftOut] could not be priced. */
data class HoldingsMove(val percent: Double, val priced: Int, val leftOut: List<String>)

data class WeekAlerts(
    val total: Int,
    /** Most frequent first. */
    val counts: List<Pair<AlertType, Int>>,
    /** Newest first. */
    val latest: List<RungAlert>,
    /** Set when the log began part way into the week, so that the count is not read as the whole week's. */
    val since: LocalDate? = null,
)

/**
 * A dividend ([perShare], null when the amount is not stated; [atLeast] when only part of it is)
 * or a change to the shares ([action]).
 */
data class AheadExDate(
    val symbol: String,
    val date: LocalDate,
    val perShare: Double? = null,
    val action: PriceAction? = null,
    val atLeast: Boolean = false,
) {
    val label: String
        get() = when {
            action != null -> action.name.lowercase().replaceFirstChar(Char::uppercase)
            perShare == null -> "Dividend, amount not stated"
            else -> "Dividend ${if (atLeast) "at least " else ""}₹${BigDecimal.valueOf(perShare).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()} a share"
        }
}

data class AheadResults(val symbol: String, val date: LocalDate)

/** An issue opening, or else listing, on [date]. */
data class AheadIpo(val name: String, val date: LocalDate, val opens: Boolean, val board: IpoBoard)

data class WeekAhead(val results: List<AheadResults>, val exDates: List<AheadExDate>, val ipos: List<AheadIpo>)

data class WeeklyReview(
    /** The Monday of the week reviewed. */
    val weekOf: LocalDate,
    /** False when nothing is followed or held. */
    val hasStocks: Boolean,
    /** Every priced stock, best first. */
    val moves: List<WeekMove>,
    val gainers: List<WeekMove>,
    val losers: List<WeekMove>,
    /** Stocks with no usable prices for the week: not known, which is not the same as unchanged. */
    val notPriced: List<String>,
    /** The last session the moves reach; null when nothing is priced. */
    val pricedTo: LocalDate?,
    val holdings: HoldingsMove?,
    val alerts: WeekAlerts,
    val ahead: WeekAhead,
    /** Whether any shares are held; without this, no [holdings] could mean none held or none priced. */
    val hasHoldings: Boolean = false,
) {
    companion object {
        private const val SHOWN = 3
        private const val LATEST_ALERTS = 5
        private const val NAMED = 4
        private const val MAX_LINES = 6
        private val SEND_FROM = LocalTime.of(18, 0)
        private val SEND_UNTIL = LocalTime.of(8, 30)

        /** How far the open's jump can be from a listed ratio and still be read as that action. */
        private const val RATIO_TOLERANCE = 0.05

        /** Scheduled notices and reminders, not alerts that rang. By name, the weekly one among them. */
        private val NOT_ALERTS = setOf("WEEKLY", "MORNING_BRIEF", "EVENING_WRAP", "LOGIN")

        private fun day(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

        /** The Monday of the latest week whose sessions are over: this week's on a weekend, else last week's. */
        fun weekOf(today: LocalDate): LocalDate {
            val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            return if (today.dayOfWeek >= DayOfWeek.SATURDAY) monday else monday.minusWeeks(1)
        }

        /**
         * Whether [saved] is missing, about a week that is no longer the latest finished one, or
         * built when there was no stock and there is one now ([hasStocksNow]).
         */
        fun outdated(saved: WeeklyReview?, nowMillis: Long, hasStocksNow: Boolean): Boolean =
            saved == null || saved.weekOf != weekOf(day(nowMillis)) || !saved.hasStocks && hasStocksNow

        /**
         * The week to send a review of now, to be remembered as [lastSent] once posted; null when
         * it is not time. The time is Sunday from 18:00 to Monday 08:30 IST, and quiet hours are
         * waited out: a review they cover until after 08:30 on Monday is skipped.
         */
        fun dueWeek(nowMillis: Long, lastSent: LocalDate?, settings: AlertSettings, weeklyOn: Boolean): LocalDate? {
            if (!settings.enabled || !weeklyOn) return null
            val now = Instant.ofEpochMilli(nowMillis).atZone(MarketClock.ZONE)
            val time = now.toLocalTime()
            val inWindow = now.dayOfWeek == DayOfWeek.SUNDAY && time >= SEND_FROM ||
                now.dayOfWeek == DayOfWeek.MONDAY && time < SEND_UNTIL
            if (!inWindow || NotificationPolicy.isQuiet(nowMillis, settings)) return null
            return weekOf(now.toLocalDate()).takeIf { it != lastSent }
        }

        /**
         * @param bars stored daily bars by symbol, as they are held; splits and bonuses are taken out here.
         * Finished bars only: the caller must leave out the one still forming, or its price is read as a close.
         * @param priceEvents the market's ex-dates that change a price, past and ahead.
         * @param holdings shares held now, by symbol.
         * @param alertsSince the day the alert log began, if known.
         * @param muted stocks left out of the moves and the week ahead; a muted holding still counts in [HoldingsMove], unnamed when it is unpriced.
         */
        fun build(
            nowMillis: Long,
            followed: Set<String>,
            holdings: Map<String, Double>,
            bars: Map<String, List<Candle>>,
            priceEvents: List<PriceEvent>,
            alerts: List<RungAlert>,
            meetings: Map<String, List<ResultsMeeting>>,
            dividends: Map<String, ShareEvents>,
            ipos: List<IpoListing>,
            alertsSince: LocalDate? = null,
            muted: Set<String> = emptySet(),
        ): WeeklyReview {
            val week = weekOf(day(nowMillis))
            val end = week.plusDays(6)
            val stocks = (followed + holdings.keys).sorted()

            val series = stocks.associateWith { symbol ->
                series(symbol, bars[symbol].orEmpty(), priceEvents.filter { it.symbol == symbol }, week, end)
            }
            val pricedTo = series.values.mapNotNull { it?.to }.maxOrNull()
            // A series that stops short of the others is a stale one, not a shorter week.
            val priced = series.mapNotNull { (symbol, s) -> s?.takeIf { it.to == pricedTo }?.let { symbol to it } }.toMap()
            val moves = priced.filterKeys { it !in muted }.map { (symbol, s) -> WeekMove(symbol, (s.last / s.base - 1) * 100, s.from, s.partial) }
                .sortedWith(compareByDescending<WeekMove> { it.percent }.thenBy { it.symbol })

            val held = holdings.filterValues { it > 0 }
            val weighed = held.keys.filter { it in priced }
            val before = weighed.sumOf { held.getValue(it) * priced.getValue(it).base }
            val holdingsMove = if (before > 0) {
                val after = weighed.sumOf { held.getValue(it) * priced.getValue(it).last }
                HoldingsMove((after / before - 1) * 100, weighed.size, (held.keys - priced.keys - muted).sorted())
            } else null

            return WeeklyReview(
                weekOf = week,
                hasStocks = stocks.isNotEmpty(),
                moves = moves,
                gainers = moves.filter { it.percent > 0 }.take(SHOWN),
                losers = moves.filter { it.percent < 0 }.sortedWith(compareBy<WeekMove> { it.percent }.thenBy { it.symbol }).take(SHOWN),
                notPriced = stocks.filter { it !in priced && it !in muted },
                pricedTo = pricedTo,
                holdings = holdingsMove,
                hasHoldings = held.isNotEmpty(),
                alerts = alerts(alerts, week, end, alertsSince),
                ahead = ahead(week.plusWeeks(1), stocks.toSet() - muted, meetings, dividends, priceEvents, ipos),
            )
        }

        private class Span(val base: Double, val last: Double, val from: LocalDate, val to: LocalDate, val partial: Boolean)

        private fun series(symbol: String, held: List<Candle>, events: List<PriceEvent>, week: LocalDate, end: LocalDate): Span? {
            val raw = held.filter { it.close > 0 }.sortedBy { it.openTimeMillis }
            if (raw.isEmpty()) return null
            var bars = CorporateActions.adjust(raw, listed = { from, to -> events.filter { it.exDate in from..to } })
            // A small bonus moves the price less than a band allows, so only the listing tells it from trading.
            for ((date, onDay) in events.filter { it.factor != null }.groupBy { it.exDate }) {
                val at = bars.indexOfFirst { day(it.openTimeMillis) >= date }
                if (at <= 0) continue
                val shares = CorporateActions.announced(onDay) ?: continue
                val gap = gap(bars, at)
                // The source may have taken it out already, and nothing says whether it did. So it is taken out
                // only when the open jumped by the ratio, within [RATIO_TOLERANCE], and by more than by none:
                // an adjusted series' real fall is left alone. An as-traded one whose open also moved further
                // than that reads as a move.
                if (abs(gap / shares - 1) <= RATIO_TOLERANCE && abs(ln(gap / shares)) < abs(ln(gap))) {
                    bars = CorporateActions.scaled(bars, listOf(bars[at].openTimeMillis to shares))
                }
            }
            val inWeek = bars.indices.filter { day(bars[it].openTimeMillis) in week..end }
            val last = inWeek.lastOrNull() ?: return null
            // The week before's, not one left from long ago.
            val previous = (inWeek.first() - 1).takeIf { it >= 0 && day(bars[it].openTimeMillis) >= week.minusWeeks(1) }
            val base = previous ?: inWeek.first().takeIf { it != last } ?: return null
            val from = day(bars[base].openTimeMillis)
            val to = day(bars[last].openTimeMillis)
            // What a demerger took away is not known unless the gap was large enough to be taken out.
            val demerged = events.any { e ->
                e.action == PriceAction.DEMERGER && e.exDate > from && e.exDate <= to &&
                    raw.indexOfFirst { day(it.openTimeMillis) >= e.exDate }.let { it > 0 && gap(raw, it) < CorporateActions.MIN_GAP }
            }
            if (demerged) return null
            return Span(bars[base].close, bars[last].close, from, to, previous == null)
        }

        /** The close before bar [at] over its open. */
        private fun gap(bars: List<Candle>, at: Int): Double =
            bars[at - 1].close / (bars[at].open.takeIf { it > 0 } ?: bars[at].close)

        private fun alerts(log: List<RungAlert>, week: LocalDate, end: LocalDate, since: LocalDate?): WeekAlerts {
            val rung = log.filter { it.type.name !in NOT_ALERTS && day(it.at) in week..end }.sortedByDescending { it.at }
            val counts = rung.groupingBy { it.type }.eachCount().toList()
                .sortedWith(compareByDescending<Pair<AlertType, Int>> { it.second }.thenBy { it.first.ordinal })
            return WeekAlerts(rung.size, counts, rung.take(LATEST_ALERTS), since?.takeIf { it > week })
        }

        private fun ahead(
            monday: LocalDate,
            stocks: Set<String>,
            meetings: Map<String, List<ResultsMeeting>>,
            dividends: Map<String, ShareEvents>,
            priceEvents: List<PriceEvent>,
            ipos: List<IpoListing>,
        ): WeekAhead {
            val days = monday..monday.plusDays(6)
            val start = monday.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli()
            // Moved and called-off meetings are settled as they are everywhere else.
            val results = stocks.mapNotNull { symbol ->
                val inDays = ResultsDays.of(meetings[symbol].orEmpty(), start)[Formula.Fact.RESULTS_IN]?.toLong()
                inDays?.let { monday.plusDays(it) }?.takeIf { it in days }?.let { AheadResults(symbol, it) }
            }.sortedWith(compareBy({ it.date }, { it.symbol }))
            val paid = stocks.flatMap { symbol ->
                val events = dividends[symbol] ?: return@flatMap emptyList()
                val priced = events.payouts.filter { it.exDate in days }
                    .map { AheadExDate(symbol, it.exDate, perShare = it.perShare, atLeast = it.partial) }
                // A date with a priced dividend says what it lacks through that dividend's "at least".
                priced + events.unpriced.filter { date -> date in days && priced.none { it.date == date } }
                    .map { AheadExDate(symbol, it) }
            }
            val actions = priceEvents.filter { it.symbol in stocks && it.exDate in days }
                .map { AheadExDate(it.symbol, it.exDate, action = it.action) }
            val issues = ipos.flatMap { ipo ->
                listOfNotNull(
                    ipo.open?.takeIf { it in days }?.let { AheadIpo(ipo.name, it, true, ipo.board) },
                    ipo.listing?.takeIf { it in days }?.let { AheadIpo(ipo.name, it, false, ipo.board) },
                )
            }.distinct().sortedWith(compareBy({ it.date }, { it.name }))
            return WeekAhead(results, (paid + actions).distinct().sortedWith(compareBy({ it.date }, { it.symbol })), issues)
        }

        /** At most [MAX_LINES] lines for the notification; none when there is no stock to speak of. */
        fun lines(review: WeeklyReview): List<String> {
            if (!review.hasStocks) return emptyList()
            fun percent(p: Double) = String.format(Locale.US, "%+.1f%%", p)
            fun moves(list: List<WeekMove>) = list.joinToString(", ") { "${it.symbol} ${percent(it.percent)}" }
            fun named(names: List<String>): String {
                val all = names.distinct()
                return all.take(NAMED).joinToString(", ") + if (all.size > NAMED) " and ${all.size - NAMED} more" else ""
            }
            fun weekday(date: LocalDate) = date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)
            val ahead = review.ahead
            // Prices that stop before the week's last session are not the week's move.
            val lastSession = (4L downTo 0L).map { review.weekOf.plusDays(it) }.firstOrNull(MarketClock::isTradingDay)
            val short = review.pricedTo?.takeIf { lastSession != null && it < lastSession }?.let { " to ${weekday(it)}" }
            val dates = listOfNotNull(
                ahead.results.takeIf { it.isNotEmpty() }?.let { r -> "results ${named(r.map { it.symbol })}" },
                ahead.exDates.takeIf { it.isNotEmpty() }?.let { e -> "ex-dates ${named(e.map { it.symbol })}" },
            )
            return listOfNotNull(
                // With fewer than half priced, the figure would not stand for the holdings.
                review.holdings?.takeIf { it.priced >= it.leftOut.size }?.let {
                    val of = if (it.leftOut.isEmpty()) "" else " (${it.priced} of ${it.priced + it.leftOut.size} priced)"
                    "Your holdings ${percent(it.percent)}${short ?: " on the week"}$of"
                },
                review.gainers.takeIf { it.isNotEmpty() }?.let { "Up${short.orEmpty()}: ${moves(it)}" },
                review.losers.takeIf { it.isNotEmpty() }?.let { "Down${short.orEmpty()}: ${moves(it)}" },
                review.alerts.total.takeIf { it > 0 }?.let { if (it == 1) "1 alert rang" else "$it alerts rang" },
                dates.takeIf { it.isNotEmpty() }?.let { "Next week: ${it.joinToString("; ")}" },
                ahead.ipos.takeIf { it.isNotEmpty() }?.let { list ->
                    "IPOs: " + named(list.map { "${it.name} ${if (it.opens) "opens" else "lists"} ${weekday(it.date)}" })
                },
            ).take(MAX_LINES)
        }
    }
}
