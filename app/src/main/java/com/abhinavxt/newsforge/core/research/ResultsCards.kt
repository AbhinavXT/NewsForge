package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ResultsDays
import com.abhinavxt.newsforge.core.scan.ResultsMeeting
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs

/** One figure as the card writes it; [up] is null when there is no direction to colour. */
data class ResultsRow(val label: String, val now: String, val then: String, val change: String, val up: Boolean?, val spoken: String)

/** A fresh quarter as the stock page shows it. [yearAgo] says whether there is a year before to set beside it. */
data class ResultsCardModel(
    val quarter: String,
    val basis: String,
    val filed: String,
    val yearAgo: Boolean,
    val rows: List<ResultsRow>,
    val notes: List<String>,
    val forecast: List<ForecastCheck>,
    val url: String?,
)

object ResultsCards {
    /** How long after filing the card stays. */
    const val SHOWN_DAYS = 10L
    private const val MEETING_DAYS = 10
    private const val UNKNOWN = "not known"
    private const val OPERATING = "Operating profit"
    private const val EPS = "EPS"
    private const val ADJUSTED = "year ago adjusted"
    private val DATE = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

    /** Whether the company's results meeting was lately enough for its figures to be worth asking for. */
    fun metLately(meetings: List<ResultsMeeting>, nowMillis: Long): Boolean =
        ResultsDays.of(meetings, nowMillis)[Formula.Fact.RESULTS_AGO]?.let { it <= MEETING_DAYS } == true

    /** Null when the newest quarter held is not fresh, or nothing is held. The group's figures where both are. */
    fun of(quarters: List<QuarterFigures>, events: List<PriceEvent>, forecast: Forecast?, nowMillis: Long): ResultsCardModel? {
        val now = quarters.maxWithOrNull(compareBy<QuarterFigures> { it.quarterEnd }.thenBy { it.consolidated }) ?: return null
        val today = Instant.ofEpochMilli(nowMillis).atZone(MarketClock.ZONE).toLocalDate()
        val days = ChronoUnit.DAYS.between(now.filedAt.toLocalDate(), today)
        if (days > SHOWN_DAYS) return null
        val day = quarters.asSequence().map { ResultFigures.compare(now, it, forecast, events) }.firstOrNull { it.yearAgo != null }
            ?: ResultFigures.compare(now, null, forecast, events)
        val compared = day.yearAgo != null
        // A lender's interest is its main cost, so it has no operating profit to show.
        val lines = day.lines.filter { !(now.lender && it.label == OPERATING) }
        return ResultsCardModel(
            quarter = quarterName(now.quarterEnd),
            basis = if (now.consolidated) "Consolidated" else "Standalone",
            filed = "Filed ${DATE.format(now.filedAt)}, " + when {
                days <= 0 -> "today"
                days == 1L -> "yesterday"
                else -> "$days days ago"
            },
            yearAgo = compared,
            rows = lines.map { row(it, compared) },
            notes = listOfNotNull("EPS a year ago is adjusted for a split or bonus.".takeIf { lines.any { it.note?.contains(ADJUSTED) == true } }),
            forecast = day.vsForecast,
            url = now.url,
        )
    }

    /** "Q2 FY27", of the April to March year. */
    private fun quarterName(end: LocalDate): String {
        val quarter = (end.monthValue + 8) % 12 / 3 + 1
        val year = if (end.monthValue <= 3) end.year else end.year + 1
        return "Q$quarter FY%02d".format(Locale.US, year % 100)
    }

    private fun row(line: ResultLine, compared: Boolean): ResultsRow {
        val eps = line.label == EPS
        val now = line.now
        val then = line.then
        // The restating of an older figure is said once under the table, not in its change.
        val note = line.note?.substringBefore(", $ADJUSTED")?.takeUnless { it.startsWith(ADJUSTED) }
        val change = when {
            !compared -> ""
            line.growthPct != null -> "%+.0f%%".format(Locale.US, line.growthPct).let { if (it == "+0%" || it == "-0%") "0%" else it }
            note != null -> note
            else -> UNKNOWN
        }
        val up = if (now == null || then == null || now == then) null else now > then
        val spoken = buildString {
            append(line.label).append(": ").append(said(now, eps))
            if (compared) {
                append(", a year ago ").append(said(then, eps))
                when {
                    line.growthPct != null -> append(
                        when {
                            change == "0%" -> ", no change"
                            line.growthPct > 0 -> ", up ${change.removePrefix("+")}"
                            else -> ", down ${change.removePrefix("-")}"
                        },
                    )
                    note != null -> append(", ").append(note)
                }
            }
        }
        return ResultsRow(line.label, shown(now, eps), if (compared) shown(then, eps) else "", change, up, spoken)
    }

    /** Money in crore rupees, earnings a share in rupees. */
    private fun amount(value: Double, eps: Boolean): String =
        "%,.${if (eps || abs(value) < 100) 2 else 0}f".format(Locale.US, abs(value))

    private fun shown(value: Double?, eps: Boolean) = value?.let { (if (it < 0) "−" else "") + "₹" + amount(it, eps) } ?: UNKNOWN

    private fun said(value: Double?, eps: Boolean) = value?.let {
        (if (it < 0) "minus " else "") + amount(it, eps) + if (eps) " rupees" else " crore rupees"
    } ?: UNKNOWN
}
