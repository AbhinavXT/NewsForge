package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.assist.AskContext.pct
import com.abhinavxt.newsforge.core.calendar.CalendarGrouping
import com.abhinavxt.newsforge.core.calendar.MarketDates
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.ipo.IpoListing
import com.abhinavxt.newsforge.core.ipo.IpoStatus
import com.abhinavxt.newsforge.core.market.FlowDay
import com.abhinavxt.newsforge.core.market.FlowHistory
import com.abhinavxt.newsforge.core.market.HeadlineIndex
import com.abhinavxt.newsforge.core.market.MoodReading
import com.abhinavxt.newsforge.core.market.MorningBrief
import com.abhinavxt.newsforge.core.market.MorningBriefs
import com.abhinavxt.newsforge.core.market.PreOpenRow
import com.abhinavxt.newsforge.core.market.PreOpenSnapshot
import com.abhinavxt.newsforge.core.market.Quadrant
import com.abhinavxt.newsforge.core.market.SectorRotation
import com.abhinavxt.newsforge.core.plan.JournalEntry
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.quote.OptionChainSummary
import com.abhinavxt.newsforge.core.quote.OptionStrike
import com.abhinavxt.newsforge.core.quote.PriceAlerts.rupees
import com.abhinavxt.newsforge.core.quote.SectorBreadth
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.scan.MarketMovers
import com.abhinavxt.newsforge.core.scan.MarketMoversBuilder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the market commands and `health` say. */
object MarketAnswers {
    private const val MAX_LINES = 12
    private const val MIN_GAP = 1.0
    private const val CALENDAR_DAYS = 14L
    private val PRE_OPEN = LocalTime.of(9, 0)

    private val DATE = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val DAY_DATE = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
    private val NSE_DATE = DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH)

    private fun at(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE)
    private fun date(millis: Long): LocalDate = at(millis).toLocalDate()
    private fun moment(millis: Long) = "${DATE.format(at(millis))} ${TIME.format(at(millis))}"

    /** The trading day that figures read at [millis] belong to. */
    fun sessionOf(millis: Long): LocalDate = when (MarketClock.phase(millis)) {
        MarketPhase.OPEN, MarketPhase.POST_CLOSE -> date(millis)
        else -> date(MarketClock.lastCloseMillis(millis))
    }

    const val RECENT_MILLIS = 15L * 60 * 1000

    /** Read in the last quarter hour, or, with the market shut, after the close of the session still current. */
    fun recent(millis: Long, now: Long): Boolean {
        if (now - millis <= RECENT_MILLIS) return true
        val session = sessionOf(now)
        return MarketClock.phase(now) != MarketPhase.OPEN && millis >= MarketClock.closeMillis(session)
    }

    /** "as of 14:02" for today's figures, else the session they are from. */
    fun stamp(millis: Long, now: Long): String {
        val session = sessionOf(millis)
        return if (session == date(now)) "as of ${TIME.format(at(millis))}" else "session of ${DATE.format(session)}"
    }

    private fun capped(lines: List<String>, max: Int = MAX_LINES): List<String> =
        if (lines.size <= max) lines else lines.take(max) + "and ${lines.size - max} more"

    private fun missingLine(missing: List<String>) =
        if (missing.isEmpty()) null else "Could not be read: ${missing.joinToString(", ")}."

    private fun answer(lines: List<String?>, symbols: List<String> = emptyList()) =
        DeskAnswer(lines.filterNotNull().joinToString("\n"), symbols.distinct())

    // preopen

    private fun gap(row: PreOpenRow) = "${row.symbol} ${pct(row.gapPercent)} at ${rupees(row.price)}"

    fun preOpen(
        snapshot: PreOpenSnapshot,
        mine: Set<String>,
        journal: List<JournalEntry>,
        paper: List<PaperTrade>,
        answered: Boolean,
        now: Long,
    ): DeskAnswer {
        val day = snapshot.stampedAt?.let { runCatching { LocalDate.parse(it.trim().substringBefore(' '), NSE_DATE) }.getOrNull() }
        val heading = when {
            day == date(now) -> "Pre-open of F&O stocks, ${snapshot.stampedAt?.substringAfter(' ')}."
            day != null -> "This is the pre-open of ${DATE.format(day)}, not today's (F&O stocks)."
            else -> "Pre-open of F&O stocks, stamped ${snapshot.stampedAt ?: "with no time"}."
        }
        val unanswered = if (answered) null else "NSE did not answer; this list was read ${moment(snapshot.fetchedAtMillis)}."
        val gappers = snapshot.gappers(MIN_GAP, 200)
        val own = gappers.filter { it.symbol in mine }
        val biggest = gappers.take(5)
        // Stops are only judged against an auction that is today's.
        val stops = if (day != date(now)) emptyList() else {
            val prices = snapshot.rows.associate { it.symbol to it.price }
            fun through(kind: String, symbol: String, long: Boolean, stop: Double): String? {
                val price = prices[symbol] ?: return null
                if (if (long) price > stop else price < stop) return null
                return "$symbol opens at ${rupees(price)}, through the ${rupees(stop)} stop of your $kind trade."
            }
            // A trade entered after the auction cannot have gapped through its stop.
            val auction = day.atTime(PRE_OPEN).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
            journal.filter { it.open && it.hasStop && it.openedAtMillis < auction }.mapNotNull { through("logged", it.symbol, it.long, it.stop) } +
                paper.filter { it.open && !it.pending && it.openedAtMillis < auction }.mapNotNull { t -> t.stop?.let { through("paper", t.symbol, t.long, it) } }
        }
        val body = if (gappers.isEmpty()) {
            listOf("No F&O stock gaps ${MIN_GAP.toInt()}% or more.")
        } else {
            listOf(
                if (own.isEmpty()) "None of yours gaps ${MIN_GAP.toInt()}% or more." else "Yours: " + capped(own.map(::gap), 8).joinToString("; "),
                "Biggest: " + biggest.joinToString("; ", transform = ::gap),
            )
        }
        // The last line of the body is the market's; the stops and the line about "yours" are the reader's.
        val public = listOfNotNull(heading, unanswered, body.last()).joinToString("\n")
        return answer(
            listOf(heading, unanswered) + capped(stops, 5) + body,
            own.map { it.symbol } + biggest.map { it.symbol } + stops.map { it.substringBefore(' ') },
        ).copy(shade = public)
    }

    // brief

    fun brief(brief: MorningBrief, missing: List<String>, pricesRead: Boolean, now: Long): DeskAnswer = answer(
        listOf("Brief for ${DATE.format(brief.day)}. Moves: ${stamp(brief.builtAtMillis, now)}.") +
            brief.market +
            MorningBriefs.lines(brief).ifEmpty {
                listOf(if (pricesRead) "No stock stands out." else "The prices could not be read, so no stock was picked.")
            } +
            missingLine(missing),
        brief.focus.map { it.symbol },
    )

    /** One stock's brief; a null line is a part that could not be read, and says so itself. */
    fun stockBrief(
        symbol: String,
        price: String?,
        valuation: String?,
        headlines: List<String>?,
        next: String?,
        alerts: Int?,
        trades: List<String>?,
    ): DeskAnswer = answer(
        listOf(
            price ?: "$symbol: no price could be read.",
            "Valuation: ${valuation ?: "could not be read."}",
        ) + when {
            headlines == null -> listOf("News: could not be read.")
            headlines.isEmpty() -> listOf("News: none on the phone.")
            else -> headlines
        } + listOf(
            "Next event: ${next ?: "could not be read."}",
            when (alerts) {
                null -> "Alerts: could not be read."
                0 -> "Alerts: none armed."
                else -> "Alerts: $alerts armed."
            },
        ) + when {
            trades == null -> listOf("Open trades: could not be read.")
            trades.isEmpty() -> listOf("Open trades: none.")
            else -> capped(trades, 3)
        },
        listOf(symbol),
    )

    fun priceLine(symbol: String, last: Double, changePercent: Double?, source: String, atMillis: Long?): String {
        val change = changePercent?.let { " ${pct(it)}" }.orEmpty()
        val from = if (source == "last close") {
            "last close" + atMillis?.let { " of ${DATE.format(at(it))}" }.orEmpty()
        } else {
            source + atMillis?.let { ", ${moment(it)}" }.orEmpty()
        }
        return "$symbol ${rupees(last)}$change ($from)"
    }

    fun headline(title: String, atMillis: Long) = "News ${DATE.format(at(atMillis))}: $title"

    fun event(event: UpcomingEvent) = "${DATE.format(at(event.dateMillis))}: ${event.title}"

    fun openTrade(kind: String, long: Boolean, quantity: Int, entry: Double, stop: Double?) =
        "$kind: ${if (long) "bought" else "sold"} $quantity at ${rupees(entry)}" + (stop?.let { ", stop ${rupees(it)}" } ?: ", no stop")

    // market

    fun market(
        mood: MoodReading?,
        indices: List<HeadlineIndex>,
        figuresAt: Long?,
        flowsDate: String?,
        missing: List<String>,
        now: Long,
    ): DeskAnswer {
        val phase = when (MarketClock.phase(now)) {
            MarketPhase.PRE_OPEN -> "Market: not open yet."
            MarketPhase.OPEN -> "Market: open."
            MarketPhase.POST_CLOSE -> "Market: closed for the day."
            MarketPhase.WEEKEND -> "Market: closed today."
        }
        return answer(
            listOf(mood?.let { "${it.level.label} (score ${it.score}). ${it.level.advice}" } ?: "Too little was read to judge the mood.") +
                mood?.reasons.orEmpty().map { (reason, point) -> "$reason (${if (point > 0) "+1" else point.toString()})" } +
                indices.take(3).map { i -> "${i.name} ${"%,.2f".format(Locale.US, i.last)}" + i.changePercent?.let { " ${pct(it)}" }.orEmpty() } +
                figuresAt?.let { "Index figures: ${stamp(it, now)}." } +
                flowsDate?.takeIf { it.isNotBlank() }?.let { "FII figure is for $it." } +
                phase +
                missingLine(missing),
        )
    }

    // movers

    fun movers(movers: MarketMovers?, now: Long): DeskAnswer {
        if (movers == null || movers.leaders.isEmpty()) {
            return DeskAnswer("No market list on the phone yet. It arrives with the next price update.")
        }
        val up = movers.leaders.take(5)
        val down = movers.laggards.take(5)
        val highs = movers.newHighs.take(5)
        val lows = movers.newLows.take(5)
        fun list(of: List<com.abhinavxt.newsforge.core.scan.Mover>) = of.joinToString(", ") { "${it.symbol} ${pct(it.changePercent)}" }
        fun names(of: List<com.abhinavxt.newsforge.core.scan.Mover>, all: Int) =
            if (of.isEmpty()) "none" else of.joinToString(", ") { it.symbol } + when {
                all <= of.size -> ""
                // The source stops at its own limit, so a full list may have left some out.
                all >= MarketMoversBuilder.MAX_PER_LIST -> " and at least ${all - of.size} more"
                else -> " and ${all - of.size} more"
            }
        return answer(
            listOf(
                "${movers.index}, ${stamp(movers.takenAtMillis, now)}.",
                "Top: ${list(up)}",
                "Bottom: ${list(down)}",
                "52-week highs: ${names(highs, movers.newHighs.size)}",
                "52-week lows: ${names(lows, movers.newLows.size)}",
            ),
            (up + down + highs + lows).map { it.symbol },
        )
    }

    // sectors

    /** [history] is null when it could not be read. */
    fun sectors(today: Collection<SectorBreadth>, history: List<SectorRotation>?, expected: Int, historyAt: Long?, now: Long): DeskAnswer {
        val daily = if (today.isEmpty()) {
            listOf("Today's sector moves are not on the phone yet. They arrive with the next price update.")
        } else {
            listOf(
                "Middle move, stocks counted, ${stamp(today.maxOf { it.atMillis }, now)}:",
                today.sortedByDescending { it.medianChangePercent }
                    .joinToString(", ") { "${it.sector.label} ${pct(it.medianChangePercent)} (${it.constituents})" },
            )
        }
        val rotation = if (history.isNullOrEmpty()) {
            listOf("Sector history could not be read.")
        } else {
            listOf("Against the Nifty" + historyAt?.let { ", ${stamp(it, now)}" }.orEmpty() + ":") +
                Quadrant.entries.mapNotNull { q ->
                    history.filter { it.quadrant == q }.takeIf { it.isNotEmpty() }
                        ?.let { list -> "${q.label}: ${list.joinToString(", ") { it.label }}" }
                } +
                listOfNotNull((expected - history.size).takeIf { it > 0 }?.let { "History of $it of $expected sectors could not be read." })
        }
        return answer(daily + rotation)
    }

    // flows

    fun flows(days: List<FlowDay>, read: Boolean): DeskAnswer {
        val summary = FlowHistory.summary(days)
        val latest = summary.latest
            ?: return DeskAnswer(if (read) "No day of FII and DII figures is kept yet." else "NSE's figure could not be read. No days are kept yet.")
        fun crore(v: Double) = (if (v < 0) "sold ₹" else "bought ₹") + "%,.0f cr".format(Locale.US, kotlin.math.abs(v))
        fun streak(n: Int) = "${if (n > 0) "buying" else "selling"} ${kotlin.math.abs(n)} in a row"
        fun sums(n: Int, fii: Double?, dii: Double?) =
            if (fii == null || dii == null) "$n sessions: not enough days kept." else "$n sessions: FII ${crore(fii)}, DII ${crore(dii)}."
        return answer(
            listOf(
                if (read) null else "NSE's figure could not be read. Kept days:",
                "${DATE.format(latest.date)}: FII ${crore(latest.fii)}, DII ${crore(latest.dii)}.",
                "FII ${streak(summary.fiiStreak)}, DII ${streak(summary.diiStreak)}.",
                sums(5, summary.fii5, summary.dii5),
                sums(20, summary.fii20, summary.dii20),
                "${counted(summary.days, "session")} kept on this phone.",
            ),
        )
    }

    // options

    fun options(chain: OptionChainSummary, now: Long): DeskAnswer {
        fun walls(list: List<OptionStrike>, oi: (OptionStrike) -> Double) =
            list.joinToString(", ") { "%,.0f (%,.0f)".format(Locale.US, it.strike, oi(it)) }.ifEmpty { "none" }
        return answer(
            listOf(
                "${chain.symbol} expiry ${chain.expiry}, ${stamp(chain.fetchedAtMillis, now)}.",
                chain.underlying?.let { "Index ${"%,.2f".format(Locale.US, it)}" },
                "Put-call ratio ${chain.putCallRatio?.let { "%.2f".format(Locale.US, it) } ?: "not known"}",
                chain.maxPain?.let { "Max pain ${"%,.0f".format(Locale.US, it)}" },
                "Call walls (open interest): ${walls(chain.callWalls) { it.callOi }}",
                "Put walls (open interest): ${walls(chain.putWalls) { it.putOi }}",
            ),
        )
    }

    // calendar

    /** [symbol] null is the reader's own stocks, [mine], and the market's dates. */
    fun calendar(events: List<UpcomingEvent>, mine: Set<String>, symbol: String?, now: Long): DeskAnswer {
        fun soon(e: UpcomingEvent) = CalendarGrouping.daysAway(e.dateMillis, now) in 0..CALENDAR_DAYS
        val own = events.filter { soon(it) && it.symbol != MarketDates.MARKET && (if (symbol == null) it.symbol in mine else it.symbol == symbol) }
            .sortedWith(compareBy({ it.dateMillis }, { it.symbol }))
        val lines = own.map { "${DATE.format(at(it.dateMillis))} ${it.symbol}: ${it.title}" }
        if (symbol != null) {
            return if (own.isEmpty()) {
                DeskAnswer("Nothing on the calendar for $symbol in the next $CALENDAR_DAYS days.", listOf(symbol))
            } else {
                answer(capped(lines), listOf(symbol))
            }
        }
        val none = when {
            mine.isEmpty() -> "You follow no stocks, so only market dates are listed."
            own.isEmpty() -> "Nothing for your stocks in the next $CALENDAR_DAYS days."
            else -> null
        }
        val market = MarketDates.upcoming(now, CALENDAR_DAYS).map(::event)
        return answer(listOfNotNull(none) + capped(lines, 8) + capped(market, 6), own.map { it.symbol })
    }

    // holidays

    fun holidays(days: Set<LocalDate>, now: Long): DeskAnswer {
        val today = date(now)
        val state = when (MarketClock.phase(now)) {
            MarketPhase.OPEN -> "The market is open."
            MarketPhase.PRE_OPEN -> "The market has not opened yet today."
            MarketPhase.POST_CLOSE -> "The market has closed for the day."
            MarketPhase.WEEKEND -> "The market is shut today."
        }
        if (days.isEmpty()) return DeskAnswer("$state\nThe holiday list has not been read yet.")
        val next = days.filter { !it.isBefore(today) }.sorted().take(5)
        val list = if (next.isEmpty()) {
            "No later holiday is in the list read so far."
        } else {
            "Next holidays: " + next.joinToString(", ") { DAY_DATE.format(it) + if (it.year != today.year) " ${it.year}" else "" }
        }
        return DeskAnswer("$state\n$list")
    }

    // ipo

    private fun ipoLine(i: IpoListing): String = listOfNotNull(
        "${i.name} (${i.board.label}, ${i.status.label.lowercase(Locale.ROOT)})",
        i.open?.let { open -> "${DATE.format(open)}" + i.close?.let { " to ${DATE.format(it)}" }.orEmpty() },
        i.price?.let { "price ${rupees(it)}" },
        i.lot?.let { "lot $it" },
        i.subscribed?.let { "subscribed %.2fx".format(Locale.US, it) },
        i.gmp?.let { gmp -> "grey market ${rupees(gmp)}" + i.gmpPercent?.let { " (${pct(it)})" }.orEmpty() + ", unofficial" },
    ).joinToString(", ")

    fun ipos(listings: List<IpoListing>, source: String, fetchedAtMillis: Long, name: String, now: Long): DeskAnswer {
        val from = "From $source, read ${moment(fetchedAtMillis)}."
        if (name.isNotEmpty()) {
            val found = listings.filter { it.symbol.equals(name, ignoreCase = true) || it.name.contains(name, ignoreCase = true) }
            val one = found.singleOrNull()
                ?: return DeskAnswer(
                    if (found.isEmpty()) "No issue matching \"$name\" on the list. $from"
                    else "Several issues match: ${capped(found.map { it.name }, 8).joinToString(", ")}.",
                )
            return answer(
                listOf(
                    ipoLine(one),
                    one.minInvestment?.let { "Least to bid: ${rupees(it)}" },
                    one.sizeCrore?.let { "Issue size ₹${"%,.0f".format(Locale.US, it)} cr" },
                    one.allotment?.let { "Allotment ${DATE.format(it)}" },
                    one.listing?.let { "Listing ${DATE.format(it)}" },
                    from,
                ),
            )
        }
        // Statuses were worked out when the list was read; the dates settle what is still to come.
        val today = date(now)
        val live = listings.filter { it.status == IpoStatus.OPEN || it.status == IpoStatus.CLOSING_TODAY }
            .filter { it.close?.isBefore(today) != true }
            .sortedBy { it.close }
        val upcoming = listings.filter { it.status == IpoStatus.UPCOMING }.sortedBy { it.open }
        val lines = (live + upcoming).map(::ipoLine)
        return answer(capped(lines, 10).ifEmpty { listOf("No issue is open or announced.") } + from)
    }

    // health

    data class Health(
        /** Enabled feeds; null when they could not be read. */
        val feeds: Int?,
        /** Name and last success of each that is failing. */
        val failing: List<Pair<String, Long?>>,
        val zerodha: String?,
        val liveWatch: Boolean?,
        val alerts: Boolean?,
        val stockListRead: Boolean,
        val stockListAt: Long?,
    )

    fun health(h: Health, now: Long): DeskAnswer {
        fun onOff(on: Boolean?) = when (on) { true -> "on"; false -> "off"; null -> "could not be read" }
        val feeds = when {
            h.feeds == null -> "Feeds: could not be read."
            h.failing.isEmpty() -> "Feeds: ${h.feeds} on, none failing."
            else -> "Feeds: ${h.failing.size} of ${h.feeds} failing."
        }
        val failing = h.failing.map { (name, at) -> "$name: ${at?.let { "last worked ${moment(it)}" } ?: "has never worked"}" }
        val phase = when (MarketClock.phase(now)) {
            MarketPhase.PRE_OPEN -> "before the open"
            MarketPhase.OPEN -> "open"
            MarketPhase.POST_CLOSE -> "closed for the day"
            MarketPhase.WEEKEND -> "closed today"
        }
        val stocks = when {
            !h.stockListRead -> "could not be read"
            h.stockListAt == null -> "never downloaded; the built-in one is in use"
            else -> "downloaded ${DATE.format(at(h.stockListAt))}"
        }
        return answer(
            listOf(feeds) + capped(failing, 6) + listOf(
                "Zerodha: ${h.zerodha ?: "could not be read"}",
                "Live watch: ${onOff(h.liveWatch)}. Alerts: ${onOff(h.alerts)}.",
                "Stock list: $stocks.",
                "Market: $phase.",
            ),
        )
    }
}
