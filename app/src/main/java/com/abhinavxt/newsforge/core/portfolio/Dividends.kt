package com.abhinavxt.newsforge.core.portfolio

import com.abhinavxt.newsforge.core.feed.FeedDates
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** One dividend: rupees a share, to whoever held the day before [exDate]; [recordDate] when NSE gives one. */
data class Payout(
    val symbol: String,
    val exDate: LocalDate,
    val perShare: Double,
    val recordDate: LocalDate? = null,
    /** Part of what this ex-date pays has no stated amount: [perShare] is a floor. */
    val partial: Boolean = false,
)

/** A company's dividends, and the splits and bonuses that changed its share count. */
data class ShareEvents(
    val payouts: List<Payout>,
    val factors: List<Pair<LocalDate, Double>>,
    /** Those of [factors] that are bonuses, which raise the equity capital where a split does not. */
    val bonuses: List<Pair<LocalDate, Double>> = emptyList(),
    val demergers: List<LocalDate> = emptyList(),
    /** Ex-dates of dividends whose amount the subject does not state: known to be paid, never counted as 0. */
    val unpriced: List<LocalDate> = emptyList(),
)

/**
 * Rupees received or due on one payout. [afterFactor] is set when a split or bonus falls between
 * today and the ex-date: [shares] already counts the shares it adds, and [afterBonus] says which kind.
 */
data class DividendLine(val payout: Payout, val shares: Double, val afterFactor: Double? = null, val afterBonus: Boolean = false) {
    val rupees: Double get() = shares * payout.perShare
}

/** Why a price can change overnight with no trading behind it. */
enum class PriceAction { BONUS, SPLIT, CONSOLIDATION, DEMERGER, RIGHTS }

/** [factor] is the new price over the old, 0.8 for a 1:4 bonus; null when the listing does not settle it, as for rights and demergers. */
data class PriceEvent(val symbol: String, val exDate: LocalDate, val action: PriceAction, val factor: Double? = null)

/** Reads NSE's corporate actions, whose subjects are prose: "Interim Dividend - Rs 6.50 Per Share". */
object Dividends {
    private val AMOUNT = Regex("dividend\\D*?(?:rs|re|inr|₹)\\W*(\\d[\\d,]*(?:\\.\\d+)?)", RegexOption.IGNORE_CASE)
    // "Dividend - 150%": a share of the face value.
    private val PERCENT = Regex("dividend\\D*?(\\d+(?:\\.\\d+)?)\\s*%", RegexOption.IGNORE_CASE)
    private val DIVIDEND = Regex("\\bdividends?\\b", RegexOption.IGNORE_CASE)
    // Rows of these series are shares; the rest are bonds, REIT and InvIT units and the like.
    private val SHARE_SERIES = setOf("EQ", "BE")
    private val KIND = Regex("\\b(?:interim|final|special)\\b", RegexOption.IGNORE_CASE)
    /** How far a revision can move a dividend's ex-date and still be the same dividend. */
    const val MOVED_DAYS = 7L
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

    /** One dividend row as read, before revisions are settled; [perShare] null when no amount is stated. */
    private class Declared(
        val exDate: LocalDate,
        val recordDate: LocalDate?,
        val perShare: Double?,
        val partial: Boolean,
        val kinds: Set<String>,
        val newness: Pair<Long, Int>,
    ) {
        // Rows naming kinds are one dividend when they share one. A row naming none ("Dividend - Rs 5")
        // is the regular dividend: it may be an interim or final, never a special.
        fun sameKind(o: Declared) = when {
            kinds.isEmpty() && o.kinds.isEmpty() -> true
            kinds.isEmpty() -> o.kinds.any { it != "special" }
            o.kinds.isEmpty() -> kinds.any { it != "special" }
            else -> kinds.any { it in o.kinds }
        }
    }

    /**
     * [rows] are best given oldest first: when NSE gives no broadcast date, a later row is taken
     * as the newer. A revision repeats a dividend: on the same ex-date (the amount corrected, the
     * newest row wins, a stated amount over none) or with the same amount on an ex-date moved by
     * up to [MOVED_DAYS] days (the newest row's dates win).
     *
     * Only rows passed together are settled. A store that keeps parsed payouts across fetches
     * never sends them back through here, so it must apply the same newest-wins rule itself when a
     * later fetch brings a revision of a payout it already holds.
     */
    fun parse(rows: List<Map<String, String?>>): ShareEvents {
        val declared = HashMap<String, MutableList<Declared>>()
        // Kept by kind, so a bonus and a split of the same size on one day both count.
        val factors = ArrayList<Triple<LocalDate, Regex, Double>>()
        val demergers = ArrayList<LocalDate>()
        rows.forEachIndexed { index, row ->
            val symbol = row["symbol"]?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return@forEachIndexed
            val subject = row["subject"] ?: row["purpose"] ?: return@forEachIndexed
            val date = exDate(row) ?: return@forEachIndexed
            dividend(subject, row["faceVal"])?.let { d ->
                val broadcast = row["caBroadcastDate"]?.let { FeedDates.parse(it) } ?: Long.MIN_VALUE
                declared.getOrPut(symbol) { ArrayList() } +=
                    Declared(date, recordDate(row), d.perShare, d.partial, d.kinds, broadcast to index)
            }
            bonusShares(subject)?.let { factors += Triple(date, BONUS, it) }
            splitShares(subject)?.let { factors += Triple(date, SPLIT, it) }
            if (PRICE_ACTIONS.getValue(PriceAction.DEMERGER).containsMatchIn(subject)) demergers += date
        }
        val payouts = ArrayList<Payout>()
        val unpriced = ArrayList<LocalDate>()
        for ((symbol, list) in declared) {
            val newest = compareByDescending<Declared> { it.newness.first }.thenByDescending { it.newness.second }
            val kept = ArrayList<Declared>()
            for (d in list.filter { it.perShare != null }.sortedWith(newest)) {
                val revised = kept.any { k ->
                    k.sameKind(d) && (k.exDate == d.exDate ||
                        (k.perShare == d.perShare && abs(ChronoUnit.DAYS.between(k.exDate, d.exDate)) <= MOVED_DAYS))
                }
                if (!revised) kept += d
            }
            // An unstated dividend near a priced or newer unstated one of its kind is that dividend, revised.
            // One on a priced dividend's ex-date but of another kind means the date pays more than stated.
            val partialDates = HashSet<LocalDate>()
            val unstated = ArrayList<Declared>()
            for (d in list.filter { it.perShare == null }.sortedWith(newest)) {
                val near = { k: Declared -> k.sameKind(d) && abs(ChronoUnit.DAYS.between(k.exDate, d.exDate)) <= MOVED_DAYS }
                if (kept.any(near) || unstated.any(near)) continue
                if (kept.any { it.exDate == d.exDate }) partialDates += d.exDate
                unstated += d
            }
            kept.mapTo(payouts) { Payout(symbol, it.exDate, it.perShare!!, it.recordDate, it.partial || it.exDate in partialDates) }
            unstated.mapTo(unpriced) { it.exDate }
        }
        val kept = factors.distinct().sortedBy { it.first }
        return ShareEvents(
            payouts.sortedWith(compareBy({ it.exDate }, { it.symbol })),
            kept.map { it.first to it.third },
            bonuses = kept.filter { it.second == BONUS }.map { it.first to it.third },
            demergers = demergers.distinct().sorted(),
            unpriced = unpriced.distinct().sorted(),
        )
    }

    /** What one row declares: rupees a share (null when no part's amount can be read), whether some part's cannot, and the kinds named. */
    internal data class Declaration(val perShare: Double?, val partial: Boolean, val kinds: Set<String>)

    /**
     * The dividend [subject] declares: readable parts' amounts summed (an interim and a special in
     * one row), each stated in rupees or else a percentage of [faceVal]. When some parts cannot be
     * read the sum is a floor and [Declaration.partial] says so; when none can, the amount is null.
     * Null when it names no dividend. Dividends on preference shares are not the ordinary holder's.
     */
    internal fun dividend(subject: String, faceVal: String?): Declaration? {
        var named = false
        var unreadable = false
        var total = 0.0
        val kinds = HashSet<String>()
        for (part in subject.split(ACTIONS)) {
            if (!DIVIDEND.containsMatchIn(part) || NOT_SHARES.containsMatchIn(part)) continue
            named = true
            KIND.findAll(part).forEach { kinds += it.value.lowercase() }
            val stated = AMOUNT.findAll(part).mapNotNull { it.groupValues[1].replace(",", "").toDoubleOrNull() }.sum()
            val amount = if (stated > 0) stated else {
                val face = faceVal?.trim()?.toDoubleOrNull()?.takeIf { it > 0 }
                val pct = PERCENT.findAll(part).mapNotNull { it.groupValues[1].toDoubleOrNull() }.sum()
                if (face != null) face * pct / 100 else 0.0
            }
            if (amount > 0) total += amount else unreadable = true
        }
        if (!named) return null
        return if (total > 0) Declaration(total, unreadable, kinds) else Declaration(null, false, kinds)
    }

    private fun recordDate(row: Map<String, String?>): LocalDate? = (row["recDate"] ?: row["recordDate"])?.let { FeedDates.parse(it) }
        ?.let { Instant.ofEpochMilli(it).atZone(IST).toLocalDate() }

    /**
     * The whole market's rows, read per company: what a dividend store takes in. Rows of series
     * other than EQ and BE (bonds, REIT and InvIT units) are left out; a row with no series is kept.
     */
    fun dividendRows(rows: List<Map<String, String?>>): Map<String, ShareEvents> = rows
        .filter { r -> r["series"]?.trim()?.uppercase()?.takeIf { it.isNotEmpty() && it != "-" }?.let { it in SHARE_SERIES } ?: true }
        .groupBy { it["symbol"]?.trim()?.uppercase().orEmpty() }
        .filterKeys { it.isNotEmpty() }
        .mapValues { (_, r) -> parse(r) }

    /**
     * [p]'s rupees on one of today's shares: divided by every split and bonus from its ex-date
     * (a same-day one included, as the payout was on the old shares) up to [today].
     */
    fun perShareNow(p: Payout, factors: List<Pair<LocalDate, Double>>, today: LocalDate): Double =
        p.perShare / factors.filter { !it.first.isBefore(p.exDate) && !it.first.isAfter(today) }.fold(1.0) { a, f -> a * f.second }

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
        // A payout before a split was on fewer, larger shares.
        e.payouts.filter { it.exDate.isAfter(today.minusYears(1)) && !it.exDate.isAfter(today) }.sumOf { perShareNow(it, e.factors, today) } * n
    }
}
