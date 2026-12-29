package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.assist.AskContext
import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.portfolio.Dividends
import com.abhinavxt.newsforge.core.portfolio.Payout
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import com.abhinavxt.newsforge.core.quote.PriceAlerts.rupees
import com.abhinavxt.newsforge.core.news.BrokerShown
import com.abhinavxt.newsforge.core.news.NoRange
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.BusinessQuality
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.Periods
import com.abhinavxt.newsforge.core.research.Investor
import com.abhinavxt.newsforge.core.research.PeRange
import com.abhinavxt.newsforge.core.research.Position
import com.abhinavxt.newsforge.core.research.QuarterHolders
import com.abhinavxt.newsforge.core.research.ResultReadings
import com.abhinavxt.newsforge.core.research.ScoreMark
import com.abhinavxt.newsforge.core.research.SegmentTable
import com.abhinavxt.newsforge.core.research.Shareholders
import com.abhinavxt.newsforge.core.research.StrengthSnapshot
import com.abhinavxt.newsforge.core.research.Valuation
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The words for the company commands. A figure that is not held is left out. */
object CompanyAnswers {
    private const val LIST = 10

    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.US)
    private val QUARTER = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)

    fun day(date: LocalDate): String = DAY.format(date)
    fun day(millis: Long): String = day(Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate())

    private fun lender(f: Fundamentals) = "Financing Profit" in f.statements
    private fun read(f: Fundamentals) = "Screener.in page read ${day(f.fetchedAtMillis)}."
    private fun num(v: Double) = String.format(Locale.US, "%.1f", v)
    private fun crore(v: Double) = (if (v < 0) "−₹" else "₹") + String.format(Locale.US, "%,.0f cr", kotlin.math.abs(v))
    private fun change(v: Double?) = v?.let { " (${String.format(Locale.US, "%+.1f%%", it)} on a year ago)" }.orEmpty()
    private fun more(lines: List<String>, limit: Int = LIST) =
        if (lines.size <= limit) lines else lines.take(limit) + "and ${lines.size - limit} more"

    fun screenerSilent(symbol: String) = "Screener.in did not answer for $symbol, and no earlier page is kept."

    fun valuation(symbol: String, f: Fundamentals, v: Valuation?, q: BusinessQuality?): String {
        if (v == null) return "These accounts are not enough for a fair value."
        val margin = v.marginPercent
        val side = if (margin >= 0) "below" else "above"
        return listOfNotNull(
            "$symbol: ${v.verdict}. Fair value ${rupees(v.fair)} against ${rupees(v.price)}.",
            "The price is ${num(kotlin.math.abs(margin))}% $side fair value.",
            listOfNotNull(v.bear?.let { "Bad case ${rupees(it)}" }, v.bull?.let { "good case ${rupees(it)}" })
                .joinToString(", ").replaceFirstChar { it.uppercase() }.ifEmpty { null },
            v.impliedGrowth?.let { "Today's price assumes earnings grow ${num(it * 100)}% a year for ten years." },
            q?.let {
                listOfNotNull(
                    "Quality: ${it.fScore} of ${it.fChecked} checks passed",
                    it.roicPercent?.let { r -> "return on capital ${num(r)}%" },
                    it.zone?.let { z -> "balance sheet $z" },
                ).joinToString(", ") + "."
            },
            "Quality checks are not made for lenders.".takeIf { lender(f) },
            "Price as on the ${read(f)}",
        ).joinToString("\n")
    }

    fun fundamentals(f: Fundamentals): String {
        fun line(vararg parts: String?) = parts.filterNotNull().joinToString(", ").ifEmpty { null }
        val lender = lender(f)
        return listOfNotNull(
            listOfNotNull(f.symbol, f.name).joinToString(": "),
            line(f.marketCapCrore?.let { "Market value ${crore(it)}" }, f.price?.let { "price ${rupees(it)}" }),
            line(f.pe?.let { "P/E ${num(it)}" }, f.priceToBook?.let { "P/B ${num(it)}" }, f.dividendYield?.let { "yield ${num(it)}%" }),
            line(
                f.roe?.let { "ROE ${num(it)}%" }, f.roce?.let { "ROCE ${num(it)}%" },
                // A lender's borrowings are its raw material.
                f.debtToEquity?.takeUnless { lender }?.let { "debt to equity ${String.format(Locale.US, "%.2f", it)}" },
            ),
            line(
                f.growth3y(f.salesGrowth)?.let { "3-year ${if (lender) "revenue" else "sales"} growth ${num(it)}% a year" },
                f.growth3y(f.profitGrowth)?.let { "profit ${num(it)}% a year" },
            ),
            line(
                f.salesYoY?.let { "Last ${Periods.noun(f.quarters)}: ${if (lender) "revenue" else "sales"} ${AskContext.pct(it)}" },
                f.profitYoY?.let { "profit ${AskContext.pct(it)} on a year ago" },
            ),
            line(f.promoterHolding?.let { "Promoters ${num(it)}%" }, f.fiiHolding?.let { "FII ${num(it)}%" }, f.diiHolding?.let { "DII ${num(it)}%" }),
            points("For", f.pros),
            points("Against", f.cons),
            read(f),
        ).joinToString("\n")
    }

    private fun points(head: String, all: List<String>): String? =
        all.take(2).takeIf { it.isNotEmpty() }?.joinToString("", "$head:") { "\n- $it" }

    /** [f] is null when Screener could not be read; the next date comes from the calendar either way. */
    fun results(symbol: String, f: Fundamentals?, next: Long?): String {
        val date = next?.let { "Next results: ${day(it)}." } ?: "No results date is known for $symbol."
        if (f == null) return "${screenerSilent(symbol)}\n$date"
        val now = ResultReadings.lines(f.quarters).lastOrNull()?.takeIf { it.quarter.sales != null || it.quarter.netProfit != null }
            ?: return "No quarterly figures for $symbol on Screener.in.\n$date"
        return listOfNotNull(
            "$symbol, ${Periods.noun(f.quarters)} to ${now.quarter.period}: ${ResultReadings.of(f.quarters)?.text ?: "no year-ago comparison"}.",
            now.quarter.sales?.let { "${if (lender(f)) "Revenue" else "Sales"} ${crore(it)}${change(now.salesYoY)}" },
            now.quarter.netProfit?.let { "Net profit ${crore(it)}${change(now.profitYoY)}" },
            date,
            read(f),
        ).joinToString("\n")
    }

    /** [events] of [type] (results or dividends), already narrowed to the reader's stocks, soonest first. */
    fun upcoming(type: EventType, events: List<UpcomingEvent>): String {
        val (title, kind) = if (type == EventType.RESULTS) "Results" to "results" else "Dividends" to "dividend"
        if (events.isEmpty()) return "No $kind date is known for the stocks you follow or hold."
        return (listOf("$title coming up for your followed and held stocks:") + more(events.map { "${day(it.dateMillis)}: ${it.symbol}" })).joinToString("\n")
    }

    /** [reports] are symbol, time and headline, newest first. */
    fun reported(reports: List<Triple<String, Long, String>>): String =
        if (reports.isEmpty()) {
            "No results from your stocks in the last three days' stories on the phone."
        } else {
            (listOf("Reported in the last three days by your followed and held stocks:") + more(reports.map { (s, at, title) -> "$s, ${day(at)}: $title" })).joinToString("\n")
        }

    /** [price] is the newest one, with where it came from. */
    fun dividends(symbol: String, events: ShareEvents?, today: LocalDate, price: Pair<Double, String>?): String {
        if (events == null) return "NSE did not answer."
        val yearAgo = today.minusYears(1)
        val (due, past) = events.payouts.filter { it.exDate.isAfter(yearAgo) }.partition { it.exDate.isAfter(today) }
        // A date with a priced dividend says what it lacks through that one's "at least".
        val (dueUnpriced, pastUnpriced) = events.unpriced
            .filter { date -> date.isAfter(yearAgo) && events.payouts.none { it.exDate == date } }
            .partition { it.isAfter(today) }
        fun amount(p: Payout) = (if (p.partial) "at least " else "") + rupees(p.perShare)
        val ahead = (
            due.map { it.exDate to "Due: ${amount(it)} a share, ex-date ${day(it.exDate)}." } +
                dueUnpriced.map { it to "Due: a dividend, amount not stated, ex-date ${day(it)}." }
            ).sortedBy { it.first }.map { it.second }
        if (past.isEmpty()) {
            val none = if (pastUnpriced.isEmpty()) "No dividend in the last year." else "$symbol paid a dividend in the last year; its amount is not stated."
            return (ahead + none).joinToString("\n")
        }
        // Adjusted for splits and bonuses, so it can be set beside today's price.
        val year = Dividends.yearly(mapOf(symbol to 1.0), mapOf(symbol to events), today)
        val adjusted = if (kotlin.math.abs(year - past.sumOf { it.perShare }) > 0.005) ", adjusted for a split or bonus" else ""
        val atLeast = if (pastUnpriced.isNotEmpty() || past.any { it.partial }) "at least " else ""
        val dated = past.map { it.exDate to "${day(it.exDate)}: ${amount(it)}" } + pastUnpriced.map { it to "${day(it)}: amount not stated" }
        return (
            listOf("$symbol paid $atLeast${rupees(year)} a share in the last year$adjusted.") +
                listOfNotNull(price?.let { (last, from) -> "Yield $atLeast${num(year / last * 100)}% on ${rupees(last)} ($from)." }) +
                more(dated.sortedByDescending { it.first }.map { it.second }, 6) +
                ahead.ifEmpty { listOf("No ex-date announced ahead.") }
            ).joinToString("\n")
    }

    /** [priced] is false when no daily prices could be had. */
    fun pe(symbol: String, f: Fundamentals, range: PeRange?, priced: Boolean): String {
        if (range == null) {
            val years = f.yearly("EPS in Rs").values
            return when {
                // Three years with a profit are what a range needs.
                (f.pe ?: 0.0) <= 0 || years.isEmpty() || years.size >= 3 && years.count { it > 0 } < 3 ->
                    "No P/E history for $symbol: it has made losses, or its earnings are not on Screener.in's page."
                !priced -> "No past prices for $symbol came back from Zerodha or NSE, and none are kept on the phone."
                else -> "Not enough history to compare $symbol's P/E with its past."
            }
        }
        return listOf(
            "$symbol P/E ${num(range.now)}: ${range.read}.",
            "Over ${range.years} years: low ${num(range.low)}, middle ${num(range.median)}, high ${num(range.high)}.",
            "It was cheaper than today in ${range.cheaperPercent}% of those months.",
            "P/E from the ${read(f)}",
        ).joinToString("\n")
    }

    fun segments(symbol: String, table: SegmentTable?): String {
        if (table == null) return "$symbol reports one business, or its filing could not be read."
        val lines = table.lines.map { l ->
            listOfNotNull(
                "${l.segment.name}: ${num(l.share)}% of sales",
                "sales ${crore(l.segment.sales)}${change(l.salesYoY)}",
                l.segment.profit?.let { "profit ${crore(it)}${change(l.profitYoY)}" },
            ).joinToString(", ")
        }
        return (
            listOf("$symbol by business, ${table.noun} to ${QUARTER.format(table.quarter)}:") + more(lines) +
                listOfNotNull(table.unchanged?.let { "$it, so there is no year-on-year change." })
            ).joinToString("\n")
    }

    fun holders(symbol: String, quarters: List<QuarterHolders>): String {
        val latest = quarters.maxByOrNull { it.quarter } ?: return "No shareholding filing was read for $symbol."
        val before = Shareholders.previous(quarters, latest)
        val changes = Shareholders.changes(latest, before).sortedByDescending { it.now ?: -1.0 }
        val quarter = QUARTER.format(latest.quarter)
        if (changes.isEmpty()) return "No holder over 1% is named in $symbol's filing for $quarter."
        val lines = changes.map { c ->
            listOfNotNull(
                c.name + (c.now?.let { " " + String.format(Locale.US, "%.2f%%", it) }.orEmpty()) + if (c.promoter) " (promoter)" else "",
                c.word,
            ).joinToString(", ")
        }
        return (
            listOf("$symbol, holders over 1% at $quarter:") + more(lines) +
                listOfNotNull("No earlier quarter to compare with.".takeIf { before == null })
            ).joinToString("\n")
    }

    fun knownInvestors(): String =
        "Investors followed: ${Shareholders.KNOWN.joinToString(", ") { it.name }}.\nType `investor kacholia` for one."

    /** The known investor meant by [typed]; [DeskProblem] when none or several are. */
    fun investor(typed: String): Investor {
        val words = Shareholders.words(typed)
        val found = Shareholders.KNOWN.filter { i -> words.isNotEmpty() && (i.aliases + i.name).any { Shareholders.words(it).containsAll(words) } }
        return found.singleOrNull() ?: throw DeskProblem(
            if (found.isEmpty()) "No investor called \"$typed\" is followed. Type `investor` for the names."
            else "Which one? ${found.joinToString(", ") { it.name }}.",
        )
    }

    fun positions(investor: Investor, positions: List<Position>, companies: Int): String {
        if (companies == 0) return "No filings read yet. Start it on the Investors screen."
        val from = "From the ${counted(companies, "company", "companies")} read so far. A namesake would be counted too."
        if (positions.isEmpty()) return "${investor.name} is not named above 1% in any of them.\n$from"
        val lines = positions.map { p ->
            listOfNotNull(
                p.symbol + (p.change.now?.let { " " + String.format(Locale.US, "%.2f%%", it) }.orEmpty()) + " at ${QUARTER.format(p.quarter)}",
                p.change.word,
            ).joinToString(", ")
        }
        return (listOf("${investor.name}:") + more(lines) + from).joinToString("\n")
    }

    /** The stocks [positions] names on screen. */
    fun shown(positions: List<Position>): List<String> = positions.take(LIST).map { it.symbol }

    /** @param from where [BrokerShown.price] is from, when known. */
    fun targets(symbol: String, shown: BrokerShown, from: String?): String {
        val view = shown.view
        if (shown.listed == 0) return "No broker call on $symbol found in the headlines on the phone, and none from Google News."
        val c = view.consensus
        val ratings = shown.ratingLine()
        val head = if (c == null) {
            "$symbol broker calls: ${shown.countLine()}."
        } else {
            "$symbol broker targets: middle ${BrokerShown.money(c.median)}, from ${BrokerShown.money(c.low)} to ${BrokerShown.money(c.high)}, ${c.count} notes."
        }
        val why = shown.noRangeLine()?.let { if (shown.noRange == NoRange.HEADLINES) "$it Open its page in the app, then ask again." else it }
        val last = shown.price?.takeIf { c != null }
        return (
            listOfNotNull(
                head,
                ratings,
                why,
                last?.let { "The middle is ${AskContext.pct((c!!.median / it - 1) * 100)} from ${BrokerShown.money(it)}${from?.let { f -> " ($f)" }.orEmpty()}." },
            ) + view.notes.take(3).map { n ->
                listOfNotNull("${day(n.publishedAt)}: ${BrokerShown.money(n.price)}", n.source.ifEmpty { null }, n.title.ifEmpty { null }).joinToString(", ")
            } + "Read from headlines, so check the story."
            ).joinToString("\n")
    }

    /**
     * The newest of the stored [snapshots] and ledger [marks]; nothing is worked out here.
     * A mark from the snapshot's day or later wins: the sweep after the close writes one over the day's,
     * and a weekend sweep dates its mark after the session its snapshot is for.
     * Only a snapshot keeps reasons, so they are shown when its score is the one shown.
     *
     * shortcut: neither records a time, so on a day the market sweep writes no mark, a page opened before it
     * still wins; needs a timestamp on the snapshot to settle.
     */
    fun score(symbol: String, snapshots: List<StrengthSnapshot>, marks: List<ScoreMark>): String {
        val own = snapshots.filter { it.symbol == symbol }
        val newest = own.maxOfOrNull { it.day }
        val mark = marks.maxByOrNull { it.day }?.takeIf { newest == null || it.day >= newest }
        val latest = own.filter { it.day == newest }
        val snapshot = latest.firstOrNull { it.score == mark?.score } ?: latest.firstOrNull()
        val (score, verdict, on) = mark?.let { Triple(it.score, it.verdict, it.day) }
            ?: snapshot?.let { Triple(it.score, it.verdict, it.day) }
            ?: return "$symbol has not been scored yet. Open its page to score it."
        val earlier = marks.filter { it.day < on }.maxByOrNull { it.day }
        val reasons = snapshot?.takeIf { it.score == score }
        return listOfNotNull(
            "$symbol buy score $score of 100: ${verdict.label}, worked out ${day(LocalDate.parse(on))}.",
            reasons?.topFor?.let { "For: $it" },
            reasons?.topAgainst?.let { "Against: $it" },
            earlier?.let {
                val moved = score - it.score
                val how = if (moved == 0) "Unchanged" else if (moved > 0) "Up $moved" else "Down ${-moved}"
                "$how from ${it.score} on ${day(LocalDate.parse(it.day))}."
            },
        ).joinToString("\n")
    }
}
