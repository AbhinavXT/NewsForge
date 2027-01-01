package com.abhinavxt.newsforge.core.assist

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Technicals
import com.abhinavxt.newsforge.core.scan.EventGaps
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.LeftOut
import com.abhinavxt.newsforge.core.scan.ScanEngine
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanRule
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The app's data as text for the assistant: compact, labelled sections, newest and most
 * relevant first, each capped so a busy day cannot crowd out the rest.
 */
object AskContext {

    data class Quote(val symbol: String, val last: Double?, val changePercent: Double?, val tag: String? = null)

    data class HoldingLine(
        val symbol: String, val quantity: Double?, val average: Double?, val last: Double?,
        val changePercent: Double?, val score: Int?, val verdict: String?, val reason: String? = null,
    )

    data class Strength(val symbol: String, val score: Int, val verdict: String, val day: String, val topFor: String?, val topAgainst: String?)

    data class Story(val title: String, val category: String, val symbols: List<String>, val source: String, val publishedAt: Long, val impact: String? = null)

    data class Section(val title: String, val lines: List<String>)

    data class Snapshot(
        val nowMillis: Long,
        val market: List<String> = emptyList(),
        val followed: List<Quote> = emptyList(),
        val holdings: List<HoldingLine> = emptyList(),
        val strengths: List<Strength> = emptyList(),
        val stories: List<Story> = emptyList(),
        val scans: List<String> = emptyList(),
        val alerts: List<String> = emptyList(),
        val extra: List<Section> = emptyList(),
        /** The reader has not let this assistant see what they hold, so it must not guess. */
        val holdingsWithheld: Boolean = false,
    )

    private val IST: ZoneId = ZoneId.of("Asia/Kolkata")
    private val STAMP = DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm", Locale.ENGLISH)
    private val TIME = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH)

    const val MAX_STORIES = 60
    const val MAX_LINES = 80

    /** The scans each stock passes, one line a stock, and those a bonus or the like kept from being judged. */
    fun scans(bars: Map<String, List<Candle>>, rules: List<ScanRule>, facts: Map<String, Map<Formula.Fact, Double>>, gaps: Map<String, EventGaps>, newerThanMillis: Long): List<String> {
        val ran = bars.filterValues { it.isNotEmpty() }
        val lines = ran.mapNotNull { (symbol, own) ->
            val hits = ScanEngine.run(symbol, own, rules, newerThanMillis, facts[symbol].orEmpty(), gaps[symbol] ?: EventGaps.NONE)
            if (hits.isEmpty()) null else "$symbol: " + hits.take(5).joinToString { it.rule.name + when {
                it.rule.noStreak -> if (it.bonusUnchecked) " (${EventGaps.UNCHECKED})" else ""
                else -> (if (it.fresh) " (new" else " (${it.streak} sessions") + (if (it.bonusUnchecked) ", ${EventGaps.UNCHECKED})" else ")")
            } }
        }
        val out = ran.mapNotNull { (symbol, own) -> gaps[symbol]?.let { ScanEngine.leftOut(symbol, own, rules, newerThanMillis, facts[symbol].orEmpty(), it).values.firstOrNull() } }
        return lines + listOfNotNull(LeftOut.note(out), ScanResults.missingNote(rules, facts, bars))
    }

    /**
     * [t] without the returns and the 52-week high that a bonus or the like moved the price inside, as the
     * scans leave them out, and a line naming the event. [gaps] are those of [bars] with the live price in.
     */
    fun guarded(t: Technicals, bars: List<Candle>, gaps: EventGaps): Pair<Technicals, String?> {
        // A return over n sessions starts n bars back; the year's high is read off the last 250.
        fun spans(index: Set<Int>, back: Int) = index.filter { it >= bars.size - back }
        val hidden = Technicals.PERIODS.filter { (label, n) -> label in t.returns && spans(gaps.known.keys, n).isNotEmpty() }.map { it.first }
        val high = t.yearHigh != null && spans(gaps.known.keys, YEAR_BARS - 1).isNotEmpty()
        val names = hidden.map { "$it return" } + listOfNotNull("52-week high".takeIf { high })
        val events = spans(gaps.known.keys, YEAR_BARS - 1).sorted().map { gaps.known.getValue(it) }.distinct()
        val note = listOfNotNull(
            "Left out: ${names.joinToString()}, because of the ${events.joinToString(" and the ") { "${EventGaps.word(it)} on ${ScanResults.date(it.exDate.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli())}" }}."
                .takeIf { names.isNotEmpty() },
            "A fall in the past year was ${EventGaps.UNCHECKED}.".takeIf { spans(gaps.doubtful, YEAR_BARS - 1).isNotEmpty() },
        ).joinToString(" ").ifEmpty { null }
        return t.copy(returns = t.returns - hidden.toSet(), yearHigh = t.yearHigh.takeUnless { high }) to note
    }

    private const val YEAR_BARS = 250

    fun render(s: Snapshot): String = buildString {
        append("# NewsForge snapshot, ").append(STAMP.format(Instant.ofEpochMilli(s.nowMillis).atZone(IST))).append(" IST\n")
        section("Market", s.market)
        section(
            "Holdings (symbol · qty @ avg · last · day · P&L · buy strength)",
            s.holdings.map { h ->
                val pnl = if (h.quantity != null && h.average != null && h.last != null) (h.last - h.average) * h.quantity else null
                val pnlPct = if (h.average != null && h.average > 0 && h.last != null) (h.last - h.average) / h.average * 100 else null
                listOfNotNull(
                    h.symbol,
                    if (h.quantity != null) "${num(h.quantity)} @ ${h.average?.let { rupees(it) } ?: "?"}" else null,
                    h.last?.let { rupees(it) },
                    h.changePercent?.let { pct(it) + " today" },
                    pnl?.let { "P&L ${rupees(it)}" + (pnlPct?.let { p -> " (${pct(p)})" } ?: "") },
                    h.score?.let { "strength $it ${h.verdict.orEmpty()}".trim() },
                    h.reason,
                ).joinToString(" · ")
            },
        )
        if (s.holdingsWithheld) section("Holdings", listOf("Not shared with you. If asked about them, say they are switched off for this assistant in its settings; do not guess."))
        section(
            "Followed stocks (symbol · last · day)",
            s.followed.map { q -> listOfNotNull(q.symbol, q.last?.let { rupees(it) }, q.changePercent?.let { pct(it) }, q.tag).joinToString(" · ") },
        )
        section(
            "Buy strength, last sweep (0–100; reasons for and against)",
            s.strengths.map { b ->
                "${b.symbol} ${b.score} ${b.verdict} (${b.day})" +
                    (b.topFor?.let { " · for: $it" } ?: "") + (b.topAgainst?.let { " · against: $it" } ?: "")
            },
        )
        section(
            "Stories and filings, newest first",
            s.stories.sortedByDescending { it.publishedAt }.take(MAX_STORIES).map { st ->
                "[${TIME.format(Instant.ofEpochMilli(st.publishedAt).atZone(IST))}] ${st.category}" +
                    (if (st.symbols.isNotEmpty()) " · ${st.symbols.joinToString(",")}" else "") +
                    " · ${st.title} (${st.source})" + (st.impact?.let { " · size: $it" } ?: "")
            },
        )
        section("Scan hits on the latest session", s.scans)
        section("Alerts set", s.alerts)
        for (x in s.extra) section(x.title, x.lines)
    }

    private fun StringBuilder.section(title: String, lines: List<String>) {
        if (lines.isEmpty()) return
        append("\n## ").append(title).append('\n')
        for (l in lines.take(MAX_LINES)) append("- ").append(l).append('\n')
        if (lines.size > MAX_LINES) append("- … and ${lines.size - MAX_LINES} more\n")
    }

    fun rupees(v: Double): String = "₹" + if (kotlin.math.abs(v) >= 1000) String.format(Locale.US, "%,.0f", v) else String.format(Locale.US, "%,.2f", v)

    fun pct(v: Double): String = String.format(Locale.US, "%+.2f%%", v)

    private fun num(v: Double) = if (v == Math.floor(v)) v.toLong().toString() else String.format(Locale.US, "%.2f", v)

    /** Words in [question] that are known symbols, for the per-stock detail. */
    fun mentionedSymbols(question: String, known: Set<String>): List<String> =
        Regex("[A-Za-z][A-Za-z0-9&-]{1,19}").findAll(question).map { it.value.uppercase(Locale.US) }
            .filter { it in known }.distinct().take(3).toList()

    /** The stocks whose detail goes with a question: the page's, then those it names, each once. */
    fun asked(about: String?, named: List<String>): List<String> = (listOfNotNull(about) + named).distinct()

    /** Said ahead of the detail, so "it" in a question means the page's stock and not an earlier one. */
    fun aboutLine(symbol: String): String = "This question is asked about $symbol: \"it\" and \"this stock\" mean $symbol.\n"

    /** What is offered to ask: about one stock when [about] is set, else about the day. */
    fun suggestions(about: String?, seesHoldings: Boolean): List<String> = when {
        about != null -> listOf(
            "Explain the buy strength of $about",
            "What changed at $about lately?",
            "The case for and against holding $about for 3 years",
        )
        seesHoldings -> SUGGESTIONS
        else -> WITHOUT_HOLDINGS
    }

    /** The suggestions that need no holdings. */
    val WITHOUT_HOLDINGS: List<String> get() = SUGGESTIONS.filterNot { "holding" in it || "portfolio" in it }

    val SUGGESTIONS: List<String> = listOf(
        "How is the market today, in three lines?",
        "Which of my holdings need a look, and why?",
        "Which followed stocks have both strong scores and fresh news?",
        "Summarise today's big filings that matter for their size",
        "What changed in my portfolio today?",
        "Explain the buy-strength score of my weakest holding",
    )
}
