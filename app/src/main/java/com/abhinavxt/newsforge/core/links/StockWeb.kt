package com.abhinavxt.newsforge.core.links

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.CompanySize
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.Quarter
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

data class MaterialLink(val use: MaterialUse, val measured: Sensitivity?)

/** Someone the company has dealt with, across every deal found. */
data class Partner(val name: String, val symbol: String?, val deals: List<Deal>) {
    val crore: Double? get() = deals.mapNotNull { it.crore }.takeIf { it.isNotEmpty() }?.sum()
    val averageDay: Double? get() = deals.mapNotNull { it.effect?.day }.takeIf { it.isNotEmpty() }?.average()
}

data class ResultLink(val atMillis: Long, val quarter: Quarter?, val profitYoY: Double?, val salesYoY: Double?, val link: String?, val effect: PriceEffect)

data class Owner(val label: String, val percent: Double, val note: String?)

/** How the stock usually takes one kind of news. */
data class Habit(val label: String, val count: Int, val averageDay: Double, val averageWeek: Double?, val rose: Int)

/** One exchange filing, as much of it as this needs. */
data class Filing(val atMillis: Long, val subject: String, val text: String, val link: String?, val document: String? = null)

data class Headline(val atMillis: Long, val title: String, val link: String)

/** A company and everything found connected to it. */
data class StockWeb(
    val symbol: String,
    val name: String,
    val industry: String?,
    val about: String?,
    val financial: Boolean,
    val materials: List<MaterialLink>,
    val deals: List<Deal>,
    val partners: List<Partner>,
    val results: List<ResultLink>,
    val owners: List<Owner>,
    val habits: List<Habit>,
    /** Sources that did not answer, so an empty branch is not read as "none". */
    val missing: List<String>,
    val size: CompanySize? = null,
) {
    /** Orders won in the year to [nowMillis]: how many, and their value where one was given. */
    fun ordersInYear(nowMillis: Long): Pair<Int, Double> {
        val won = deals.filter { it.kind == DealKind.ORDER && it.atMillis >= nowMillis - 365L * 24 * 60 * 60 * 1000 }
        return won.size to won.sumOf { it.crore ?: 0.0 }
    }

    companion object {
        /** Deal filings that leave out the price or the other side, newest first: worth opening for them. */
        fun worthReading(filings: List<Filing>): List<Filing> = filings.sortedByDescending { it.atMillis }.filter { f ->
            if (f.link?.endsWith(".pdf", ignoreCase = true) != true || !DEAL_SUBJECTS.containsMatchIn(f.subject)) return@filter false
            val text = filingText(f)
            Deals.kindOf(text) != null && (Deals.croreOf(text) == null || Deals.partnersIn(text) { false }.isEmpty())
        }

        private val PERIOD_ENDED = Regex("financial results? for the (?:period|quarter|year).{0,30}?ended ([A-Za-z]{3})[a-z]* \\d{1,2}, ?(\\d{4})", RegexOption.IGNORE_CASE)
        private val MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)

        /** Kept out of reach of [Deals]' text rules, which read subjects and prose together. */
        private val DEAL_SUBJECTS = Regex("order|contract|acqui|agreement|sale or disposal|press release|joint|tie up|general updates|updates", RegexOption.IGNORE_CASE)

        fun build(
            symbol: String,
            fallbackName: String,
            fundamentals: Fundamentals?,
            filings: List<Filing>?,
            headlines: List<Headline>,
            bars: List<Candle>,
            nifty: List<Candle>,
            prices: Map<Material, Map<LocalDate, Double>>,
            symbolsIn: (String) -> List<String>,
        ): StockWeb {
            val name = fundamentals?.name ?: fallbackName
            val short = shortName(name)
            fun isSelf(text: String) =
                text.equals(symbol, true) || text.startsWith(short, true) || short.startsWith(text, true) || symbolsIn(text) == listOf(symbol)

            val stockCloses = bars.closesByDay()
            val niftyCloses = nifty.closesByDay()
            val materials = Materials.usedBy(symbol, fundamentals?.industry, fundamentals?.broadIndustry).map { use ->
                MaterialLink(use, prices[use.material]?.let { Sensitivity.of(stockCloses, niftyCloses, it) })
            }

            val sources = filings.orEmpty().filter { DEAL_SUBJECTS.containsMatchIn(it.subject) }.map {
                DealSource(it.atMillis, filingText(it), it.link, official = true, document = it.document)
            } + headlines.filter { story ->
                // Someone else's deal, or a round-up whose amounts belong to several companies.
                val named = symbolsIn(story.title)
                val aboutIt = symbol in named || story.title.contains(short, true) || Regex("\\b${Regex.escape(symbol)}\\b").containsMatchIn(story.title)
                val partners = Deals.partnersIn(story.title, ::isSelf).flatMap(symbolsIn)
                aboutIt && (named - symbol - partners.toSet()).isEmpty()
            }.map { DealSource(it.atMillis, it.title, it.link, official = false) }
            val size = fundamentals?.let(CompanySize::of)
            val deals = Deals.collect(sources, listOf(short, symbol), ::isSelf).map { Deals.measure(it, bars, nifty, size) }

            val named = deals.flatMap { it.partners }.map { it.lowercase() }.distinct()
            // "Gemtek" and "Gemtek Technology" are one company.
            fun shortest(partner: String) = named.filter { it.length >= 4 && "$partner ".startsWith("$it ") }.minByOrNull { it.length } ?: partner
            val partners = deals.flatMap { deal -> deal.partners.map { it to deal } }
                .groupBy { (partner, _) -> symbolsIn(partner).singleOrNull() ?: shortest(partner.lowercase()) }
                .map { (key, rows) ->
                    Partner(rows.first().first, key.takeIf { it == it.uppercase() && it != symbol }, rows.map { it.second }.distinct())
                }
                .sortedWith(compareByDescending<Partner> { it.deals.size }.thenByDescending { it.crore ?: 0.0 })

            val quarters = fundamentals?.quarters.orEmpty()
            val results = filings.orEmpty().mapNotNull { filing ->
                val ended = PERIOD_ENDED.find(filing.text) ?: return@mapNotNull null
                val period = "${ended.groupValues[1].lowercase().replaceFirstChar(Char::uppercase)} ${ended.groupValues[2]}"
                val at = quarters.indexOfFirst { it.period == period }
                val quarter = quarters.getOrNull(at)
                val yearBefore = quarters.firstOrNull { it.period == yearEarlier(period) }
                period to ResultLink(
                    filing.atMillis,
                    quarter ?: Quarter(period, null, null),
                    growth(yearBefore?.netProfit, quarter?.netProfit),
                    growth(yearBefore?.sales, quarter?.sales),
                    filing.link,
                    PriceEffect.of(filing.atMillis, bars, nifty),
                )
            }.sortedBy { it.second.atMillis }.distinctBy { it.first }.map { it.second }.reversed()

            return StockWeb(
                symbol = symbol,
                name = name,
                industry = fundamentals?.industry ?: fundamentals?.broadIndustry,
                about = fundamentals?.about,
                financial = Materials.isFinancial(fundamentals?.industry, fundamentals?.broadIndustry),
                materials = materials,
                deals = deals,
                partners = partners,
                results = results,
                size = size,
                owners = owners(fundamentals),
                habits = DealKind.entries.mapNotNull { kind -> habit(kind.label, deals.filter { it.kind == kind }.mapNotNull { it.effect }) } +
                    listOfNotNull(habit("Results", results.map { it.effect })),
                missing = buildList {
                    if (fundamentals == null) add("company profile (Screener.in)")
                    if (filings == null) add("exchange filings (NSE)")
                    if (headlines.isEmpty()) add("deal headlines (Google News)")
                    if (bars.isEmpty()) add("the stock's price history")
                    if (nifty.isEmpty()) add("the Nifty's price history")
                    if (materials.any { it.use.material.code != null && prices[it.use.material] == null }) add("some material prices (CNBC)")
                },
            )
        }

        internal fun habit(label: String, effects: List<PriceEffect>): Habit? {
            val days = effects.mapNotNull { it.day }
            if (days.isEmpty()) return null
            return Habit(label, days.size, days.average(), effects.mapNotNull { it.week }.takeIf { it.isNotEmpty() }?.average(), days.count { it > 0 })
        }

        private val RELEASE_TITLE = Regex("titled\\s+[\"“]?(.+?)[\"”]?[.\"]*\\s*$")
        private val QUOTED_RELEASE = Regex("'\\s*Press Release\\s*-\\s*(.+?)'?\\.?\\s*$", RegexOption.IGNORE_CASE)
        private val PREAMBLE = Regex("^.{3,80}? has informed the Exchange (?:about|regarding|that)\\s+(?:execution of (?:an? )?)?", RegexOption.IGNORE_CASE)

        /** What a filing says, without "X Limited has informed the Exchange about". */
        internal fun filingText(f: Filing): String {
            val said = RELEASE_TITLE.find(f.text)?.groupValues?.get(1) ?: QUOTED_RELEASE.find(f.text)?.groupValues?.get(1)
                ?: f.text.replace(PREAMBLE, "")
            return if (said.startsWith(f.subject, ignoreCase = true) || f.subject.contains("press release", true) || f.subject.contains("updates", true)) said else "${f.subject}: $said"
        }

        private fun owners(f: Fundamentals?): List<Owner> = listOfNotNull(
            f?.promoterHolding?.let { Owner("Promoters", it, f.promoterChange?.let { c -> String.format(Locale.US, "%+.1f points in a year", c) }) },
            f?.fiiHolding?.let { Owner("Foreign funds", it, null) },
            f?.diiHolding?.let { Owner("Indian funds", it, null) },
        )

        private fun yearEarlier(period: String): String? =
            runCatching { YearMonth.parse(period, MONTH).minusYears(1).format(MONTH) }.getOrNull()

        private fun growth(then: Double?, now: Double?): Double? =
            if (then == null || now == null || then <= 0) null else (now - then) / then * 100

        /** "Bharat Electronics Limited" → "Bharat Electronics", as papers write it. */
        fun shortName(name: String): String =
            name.replace(Regex("""(?i)[\s,]+(ltd|limited)\.?\s*$"""), "").replace(Regex("""(?i)\s+company$"""), "").replace(Regex("""(?i)\s*\(india\)"""), "").trim()
    }
}

/** [count] points spaced evenly round an ellipse from the top, clockwise, as fractions of its radii. */
fun ringPositions(count: Int): List<Pair<Float, Float>> = List(count) { i ->
    val angle = -PI / 2 + 2 * PI * i / count
    cos(angle).toFloat() to sin(angle).toFloat()
}

/** CNBC's daily bars as closes by day. A missing value arrives as zero or a large negative. */
fun cnbcCloses(rows: List<Map<String, String?>>): Map<LocalDate, Double> = rows.mapNotNull { row ->
    val day = row["tradeTime"]?.take(8)?.let { runCatching { LocalDate.parse(it, DateTimeFormatter.BASIC_ISO_DATE) }.getOrNull() }
    val close = row["close"]?.toDoubleOrNull()?.takeIf { it > 0 }
    if (day == null || close == null) null else day to close
}.toMap()

/** Closes as bars, for the measures that take bars. */
fun Map<LocalDate, Double>.asBars(): List<Candle> = entries.sortedBy { it.key }.map { (day, close) ->
    Candle(day.atTime(MarketClock.OPEN_TIME).atZone(MarketClock.ZONE).toInstant().toEpochMilli(), close, close, close, close, 0.0)
}
