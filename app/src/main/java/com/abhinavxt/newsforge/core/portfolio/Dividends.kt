package com.abhinavxt.newsforge.core.portfolio

import com.abhinavxt.newsforge.core.feed.FeedDates
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One dividend: rupees a share, to whoever held the day before [exDate]. */
data class Payout(val symbol: String, val exDate: LocalDate, val perShare: Double)

/** A company's dividends, and the splits and bonuses that changed its share count. */
data class ShareEvents(
    val payouts: List<Payout>,
    val factors: List<Pair<LocalDate, Double>>,
    /** Those of [factors] that are bonuses, which raise the equity capital where a split does not. */
    val bonuses: List<Pair<LocalDate, Double>> = emptyList(),
    val demergers: List<LocalDate> = emptyList(),
)

/** Rupees received or due on one payout. */
data class DividendLine(val payout: Payout, val shares: Double) {
    val rupees: Double get() = shares * payout.perShare
}

/** Why a price can change overnight with no trading behind it. */
enum class PriceAction { BONUS, SPLIT, CONSOLIDATION, DEMERGER, RIGHTS }

/** [factor] is the new price over the old, 0.8 for a 1:4 bonus; null when the listing does not settle it, as for rights and demergers. */
data class PriceEvent(val symbol: String, val exDate: LocalDate, val action: PriceAction, val factor: Double? = null)

/** Reads NSE's corporate actions, whose subjects are prose: "Interim Dividend - Rs 6.50 Per Share". */
object Dividends {
    private val AMOUNT = Regex("dividend\\D*?(?:rs|re|inr|₹)\\W*(\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE)
    private val BONUS = Regex("bonus\\D*(\\d+)\\s*:\\s*(\\d+)", RegexOption.IGNORE_CASE)
    // One row can name several actions; "/-" after a price does not separate them.
    private val ACTIONS = Regex("/(?!-)|&|\\+|\\band\\b", RegexOption.IGNORE_CASE)
    // A bonus paid in these leaves the number of ordinary shares alone.
    private val NOT_SHARES = Regex("ncrps|preference|debenture|\\bncds?\\b", RegexOption.IGNORE_CASE)
    private val SPLIT = Regex("(?:split|sub-?\\s?division)\\D*(\\d+(?:\\.\\d+)?)\\D+?to\\D*(\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE)
    private val CONSOLIDATION = Regex("consolidation\\D*(\\d+(?:\\.\\d+)?)\\D+?to\\D*(\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE)
    private val IST = ZoneId.of("Asia/Kolkata")

    // The action's name alone lists it: one whose ratio is worded in an unknown way has no factor.
    private val PRICE_ACTIONS = mapOf(
        PriceAction.BONUS to Regex("\\bbonus\\b", RegexOption.IGNORE_CASE),
        PriceAction.SPLIT to Regex("\\bsplit\\b|sub-?\\s?division", RegexOption.IGNORE_CASE),
        PriceAction.CONSOLIDATION to Regex("\\bconsolidation\\b", RegexOption.IGNORE_CASE),
        PriceAction.DEMERGER to Regex("\\bde-?\\s?merger\\b", RegexOption.IGNORE_CASE),
        PriceAction.RIGHTS to Regex("\\brights\\b", RegexOption.IGNORE_CASE),
    )

    /** Every ex-date in [rows] on which the price changed for a reason other than trading; one row can name several. */
    fun priceEvents(rows: List<Map<String, String?>>): List<PriceEvent> = rows.flatMap { row ->
        val symbol = row["symbol"]?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return@flatMap emptyList()
        val subject = row["subject"] ?: row["purpose"] ?: return@flatMap emptyList()
        val date = exDate(row) ?: return@flatMap emptyList()
        PRICE_ACTIONS.filterValues { it.containsMatchIn(subject) }.keys.map { PriceEvent(symbol, date, it, factor(it, subject)) }
    }.distinct()

    private fun factor(action: PriceAction, subject: String): Double? = when (action) {
        PriceAction.BONUS -> bonusShares(subject)?.let { 1 / it }
        PriceAction.SPLIT -> splitShares(subject)?.let { 1 / it }
        PriceAction.CONSOLIDATION -> CONSOLIDATION.find(subject)?.let { m ->
            val (from, to) = m.groupValues.drop(1).map { it.toDouble() }
            (to / from).takeIf { from > 0 && to > from }
        }
        PriceAction.DEMERGER, PriceAction.RIGHTS -> null
    }

    /** Ordinary shares held after a bonus for each one before; null when [subject] names none. */
    private fun bonusShares(subject: String): Double? =
        subject.split(ACTIONS).filterNot { NOT_SHARES.containsMatchIn(it) }.firstNotNullOfOrNull { BONUS.find(it) }?.let { m ->
            val (extra, per) = m.groupValues.drop(1).map { it.toDouble() }
            ((extra + per) / per).takeIf { per > 0 }
        }

    private fun splitShares(subject: String): Double? = SPLIT.find(subject)?.let { m ->
        val (from, to) = m.groupValues.drop(1).map { it.toDouble() }
        (from / to).takeIf { to > 0 && from > to }
    }

    /** [row]'s ex-date; null when its date or symbol cannot be read. */
    fun rowDate(row: Map<String, String?>): LocalDate? = if (row["symbol"].isNullOrBlank()) null else exDate(row)

    private fun exDate(row: Map<String, String?>): LocalDate? = (row["exDate"] ?: row["exdate"])?.let { FeedDates.parse(it) }
        ?.let { Instant.ofEpochMilli(it).atZone(IST).toLocalDate() }

    fun parse(rows: List<Map<String, String?>>): ShareEvents {
        val payouts = ArrayList<Payout>()
        // Kept by kind, so a bonus and a split of the same size on one day both count.
        val factors = ArrayList<Triple<LocalDate, Regex, Double>>()
        val demergers = ArrayList<LocalDate>()
        for (row in rows) {
            val symbol = row["symbol"]?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: continue
            val subject = row["subject"] ?: row["purpose"] ?: continue
            val date = exDate(row) ?: continue
            // One row can carry an interim and a special dividend.
            AMOUNT.findAll(subject).sumOf { it.groupValues[1].toDouble() }.takeIf { it > 0 }?.let { payouts += Payout(symbol, date, it) }
            bonusShares(subject)?.let { factors += Triple(date, BONUS, it) }
            splitShares(subject)?.let { factors += Triple(date, SPLIT, it) }
            if (PRICE_ACTIONS.getValue(PriceAction.DEMERGER).containsMatchIn(subject)) demergers += date
        }
        val kept = factors.distinct().sortedBy { it.first }
        return ShareEvents(
            payouts.distinct().sortedBy { it.exDate },
            kept.map { it.first to it.third },
            bonuses = kept.filter { it.second == BONUS }.map { it.first to it.third },
            demergers = demergers.distinct().sorted(),
        )
    }

    /**
     * What the tradebook's shares have earned. [trades] are as traded: the shares held the
     * day before each ex-date are counted as they stood then, after earlier splits only.
     */
    fun received(trades: List<Trade>, events: Map<String, ShareEvents>, today: LocalDate): List<DividendLine> =
        events.values.flatMap { e ->
            e.payouts.filter { !it.exDate.isAfter(today) }.mapNotNull { p ->
                val before = trades.filter { it.symbol == p.symbol && it.date.isBefore(p.exDate) }
                val then = Portfolio.adjust(before, mapOf(p.symbol to e.factors.filter { it.first.isBefore(p.exDate) }))
                val shares = Portfolio.match(then).first.sumOf { it.quantity }
                if (shares > 1e-9) DividendLine(p, shares) else null
            }
        }.sortedByDescending { it.payout.exDate }

    /** Dividends with an ex-date still ahead, on the shares held now. */
    fun due(shares: Map<String, Double>, events: Map<String, ShareEvents>, today: LocalDate): List<DividendLine> =
        shares.flatMap { (s, n) -> events[s]?.payouts.orEmpty().filter { it.exDate.isAfter(today) }.map { DividendLine(it, n) } }
            .sortedBy { it.payout.exDate }

    /** A year's income if every company pays again what it paid in the last twelve months. */
    fun yearly(shares: Map<String, Double>, events: Map<String, ShareEvents>, today: LocalDate): Double = shares.entries.sumOf { (s, n) ->
        val e = events[s] ?: return@sumOf 0.0
        e.payouts.filter { it.exDate.isAfter(today.minusYears(1)) && !it.exDate.isAfter(today) }.sumOf { p ->
            // A payout before a split was on fewer, larger shares.
            p.perShare / e.factors.filter { !it.first.isBefore(p.exDate) && !it.first.isAfter(today) }.fold(1.0) { a, f -> a * f.second }
        } * n
    }
}
