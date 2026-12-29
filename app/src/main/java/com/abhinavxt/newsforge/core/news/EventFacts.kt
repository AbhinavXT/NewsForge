package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.calendar.ResultHeadlines
import com.abhinavxt.newsforge.core.dedupe.Headline
import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.TargetPrices
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import java.time.LocalDate
import java.util.Locale

enum class Currency { INR, USD, EUR, GBP }

/** An amount in whole units of its currency; [high] differs from [low] only for a range. */
data class Money(val currency: Currency, val low: Double, val high: Double = low)

/** [quarter] of the April to March year; [fy] is the calendar year it ends in, when the headline says. */
data class Period(val quarter: Int, val fy: Int?)

/** Who an order came from: its telling words, and its initials with "of" and "and" left out or kept. */
data class Customer(val words: Set<String>, val initials: Set<String>) {

    /** One name within the other, or one written as the other's initials. Sharing a word is not enough: two railways do. */
    fun same(o: Customer): Boolean =
        words.intersect(COMPASS) == o.words.intersect(COMPASS) && (words.containsAll(o.words) || o.words.containsAll(words) ||
            initials.any { it in o.words } || o.initials.any { it in words })

    companion object {
        /** Western Railway is not South Western Railway. */
        private val COMPASS = setOf("north", "south", "east", "west", "northern", "southern", "eastern", "western", "central")

        fun of(words: List<String>) = Customer(words.toSet(), if (words.size > 1) setOf(words.joinToString("") { it.take(1) }) else emptySet())
    }
}

/** [sure]: surely a buyer, as the Navy or NTPC is; "Tejas order" may name what is bought. */
data class Orderer(val who: Customer, val sure: Boolean)

enum class Stance { DENIED, OFF, DONE, AGAIN, NONE }

/** What kind of thing happened, read from the words; the first that fits, so a bond's rating is a rating and not a bond. */
enum class Happening(pattern: String) {
    RATING("\\b(?:credit ratings?|ratings?|aaa|aa\\+?)(?!\\w)"),
    PENALTY("\\b(?:penalt\\w+|fine[sd]?|fined)\\b"),
    CYBER("\\b(?:cyber[\\s-]?(?:attack|secur|inciden|breach|scare|event|hit)\\w*|(?:security|data)[\\s-](?:related )?(?:incident|breach|event|leak)s?|hacked|ransomware)\\b"),
    OUTAGE("\\b(?:outages?|glitch\\w*)\\b"),
    RECALL("\\brecall(?:s|ed|ing)?\\b"),
    LAYOFF("\\b(?:lay(?:s|ing)?[\\s-]?offs?|laid off|job cuts?|cuts? [\\d,]+ jobs)\\b"),
    ACCIDENT("\\b(?:fire(?! up)|blaze|blast|explosion|accident)\\b"),
    THEFT("\\b(?:robb\\w+|loot\\w*|heist|theft|stolen)\\b"),
    RESIGNATION("\\b(?:resign\\w*|steps? down|quits?)\\b"),
    APPOINTMENT("\\b(?:re-?)?appoint\\w*\\b"),
    LOAN("\\b(?:loans?(?![\\s-]+(?:rates?|growth|book|demand|fraud))|borrowings?|credit (?:line|facilit\\w+)|working capital)\\b"),
    // Tied to the start: tried at every letter, the look-aheads took half of all the time.
    ORDER("^(?=.*\\b(?:bag\\w*|w[io]ns?|winning|secur\\w+|receiv\\w+|award\\w*|clinch\\w*|gets?|got|suppl\\w+|worth|after|from|on|for|\\d+)\\b)" +
        "(?!.*\\b(?:court|tribunal|arbitration|nclt|nclat|itat)\\b).*\\b(?:orders?|contracts?)\\b"),
    STAKE("\\b(?:stakes?|acqui\\w+|takeover|merg\\w+|buyout)\\b"),
    IPO("\\bipos?\\b"),
    FUNDS("\\b(?:bonds?|ncds?|debentures?|qip|rights issue)\\b"),
    PAYOUT("\\b(?:dividend|buyback|bonus)\\b"),
    PAY("\\b(?:salar(?:y|ies)|wages?|pay hikes?)\\b"),
    RATES("\\b(?:deposit|fd|lending|loan|mclr|interest) rates?\\b"),
    ;

    private val regex = Regex(pattern, RegexOption.IGNORE_CASE)

    /** Two in a few days at one company are told apart by where, which part of it and how bad. */
    val incident: Boolean get() = this == CYBER || this == OUTAGE || this == ACCIDENT || this == THEFT

    /** Whether [word] is only the name of this kind of thing. */
    fun says(word: String): Boolean = regex.containsMatchIn(word)

    companion object {
        fun of(text: String): Happening? = entries.firstOrNull { it.regex.containsMatchIn(text) }
    }
}

/** What is paid out: [of] dividend or bonus, [type] interim or final. */
data class Payout(val of: Set<String>, val type: Set<String>)

/** So many of something: 700 buses, 2 years. [measure]: a length or size, which many events share. */
data class Count(val number: String, val of: Set<String>, val measure: Boolean)

data class Facts(
    val category: Category,
    val named: List<String>,
    /** The company is in the headline, not taken from the page. */
    val saysWho: Boolean,
    val money: List<Money>,
    val period: Period?,
    val days: Set<String>,
    val customer: Customer?,
    /** Whose order it is, where no "from" says so: "Navy contract", "Army picks". */
    val orderers: List<Orderer>,
    val stance: Stance,
    val numbers: Set<String>,
    val percents: Set<Double>,
    /** How far the share price moved: an effect of the event, not a part of it. */
    val moves: Set<Double>,
    val happening: Happening?,
    val counts: List<Count>,
    /** What was ordered, issued or repriced: radars, infrastructure (bonds). */
    val item: Set<String>,
    val places: Set<String>,
    /** The plant, office, system or arm an incident struck. */
    val sites: Set<String>,
    /** How many an accident killed and hurt. */
    val toll: Map<String, Int>,
    /** Which of several: the first tranche, the third order. */
    val ordinals: Set<String>,
    val authorities: Set<String>,
    /** How far along it is, or what came after it: planned, challenged, restored. */
    val stage: Set<String>,
    /** Overseas business or a unit, when an incident is said to be there. */
    val scope: Set<String>,
    /** Two or more companies in a row: "A, B and C". */
    val listed: Boolean,
    /** "A and other banks", "A and 6 others": a round-up, though it may name only one. */
    val others: Boolean,
    /** Who takes, keeps or leaves a post. */
    val changes: List<PostChange>,
    val deal: Deal?,
    val trade: Trade,
    /** Set when the story is one of the share price, not of an event that moved it. */
    val price: PriceMove?,
    /** Speaks of the company's profit, sales or quarter. */
    val onResults: Boolean,
    /** What a story of a share price gives as the reason. */
    val cause: Set<String>,
    val payout: Payout?,
    /** Tells readers what to do rather than what happened. */
    val advice: Boolean,
    val title: String,
    /** True for a rise, false for a fall; both when the story tells of each. */
    val direction: Set<Boolean>,
    /** Speaks of results still to come. */
    val forward: Boolean,
    /** States what happened: a figure, a movement or a verdict. */
    val outcome: Boolean,
    /** What the figures of a result are figures of. */
    val measures: Set<String>,
    /** A part of the company the story is about, such as a subsidiary. */
    val units: Set<String>,
    val words: Set<String>,
    /** The [words] that tell this event from another. */
    val telling: Set<String>,
    val headline: Set<String>,
    val filing: Boolean,
    val report: Boolean,
    /** A calendar notice, a reference page or a broker call: each stands by itself. */
    val alone: Boolean,
    val about: About,
) {
    /** The first amount in each currency. */
    val lead: Map<Currency, Money> = money.groupBy { it.currency }.mapValues { it.value.first() }
}

/** [ways]: true for up. [session]: the trading day it was on, when the story is dated. */
data class PriceMove(val ways: Set<Boolean>, val session: LocalDate?)

/** Reads from a story what decides whether it and another tell of one event. */
object EventFacts {

    /** A headline or a filing's text past this adds nothing and costs a lot to match. */
    private const val READ_CHARS = 300

    fun of(v: NewsVersion, symbol: String, lexicon: SymbolLexicon = SeedSymbols.LEXICON): Facts {
        val filing = v.feedKind.isNse
        val title = v.title.take(READ_CHARS)
        val detail = v.detail?.take(READ_CHARS)
        // A filing's title is only the name of a form; what happened is in its text.
        val text = if (filing) "$title. ${detail.orEmpty()}" else title
        val named = if (filing) {
            listOf(if (symbol in v.tags) symbol else v.tags.firstOrNull() ?: symbol)
        } else {
            v.named.ifEmpty { listOf(symbol) }
        }

        // The numbers of the rules a filing cites say nothing about the event.
        val cited = blank(text, CITATION.findAll(text).map { it.range }.toList())
        val periods = periods(cited)
        val noPeriods = blank(cited, periods.map { it.first })
        val dates = dates(noPeriods)
        val found = amounts(text)
        val amountRanges = found.map { it.range }
        // "Down 19% in 2026" is the past, not today's event.
        val anyPercent = '%' in text || text.contains("cent", ignoreCase = true)
        val past = if (anyPercent) PAST_MOVE.findAll(text).map { it.range }.toList() else emptyList()
        val now = blank(text, past)
        val spans = lexicon.spans(text)
        val names = spans.map { it.start until it.end }
        val marked = mark(now, names)
        val moveRanges = if (anyPercent) MOVE.findAll(marked).map { it.range }.toList() else emptyList()
        val percents = PERCENT.findAll(now).toList()
        val (ofPrice, ofEvent) = percents.partition { p -> moveRanges.any { p.range.first in it } }
        val spells = SPELL.findAll(noPeriods).map { it.range }.toList()
        val bare = blank(noPeriods, amountRanges + dates.map { it.first } + PERCENT.findAll(text).map { it.range } + spells + past)
        val plain = blank(noPeriods, names + amountRanges + dates.map { it.first })
        val words = tokens(plain).map { NewsWords.SAME[it] ?: it }.toSet() - NewsWords.FILLER
        val counted = NUMBER_WORD.findAll(bare).map { (NUMBER_WORDS.indexOf(it.value.lowercase(Locale.US)) + 2).toString() }
        val direction = buildSet {
            if (ROSE.containsMatchIn(now)) add(true)
            if (FELL.containsMatchIn(now)) add(false)
        }
        val happening = Happening.of(text)
        val unnamed = blank(bare, names)
        val counts = counts(unnamed)
        val places = words.filterTo(HashSet()) { it in NewsWords.PLACES }
        // No list has every town: a name right after "in" or "at" is one.
        if (!filing) SOMEWHERE.findAll(unnamed).filterNot { month(it.groupValues[1]) > 0 }.flatMap { tokens(it.groupValues[1]) }.filterNotTo(places) { saysLittle(it) || it.any(Char::isDigit) }

        val price = if (filing) null else priceMove(marked, v.at)
        val onResults = ON_RESULTS.containsMatchIn(text)
        val incident = happening?.incident == true

        return Facts(
            category = v.category,
            named = named,
            saysWho = filing || v.named.isNotEmpty(),
            money = found.filterNot { it.aside }.map { it.money },
            period = periods.firstOrNull()?.second,
            days = dates.flatMapTo(HashSet()) { it.second },
            customer = customer(blank(noPeriods, dates.map { it.first })),
            // A filing's "does not fall within related party transactions" denies nothing.
            stance = if (!filing && NEGATED.containsMatchIn(text)) Stance.DENIED else if (incident && ONCE_MORE.containsMatchIn(text)) Stance.AGAIN else STANCES.firstOrNull { it.second.containsMatchIn(noPeriods) }?.first ?: Stance.NONE,
            orderers = if (filing || happening != Happening.ORDER) emptyList() else orderers(blank(bare, spans.filter { it.symbol == named.first() }.map { it.start until it.end })),
            numbers = (NUMBER.findAll(bare).map { it.value.replace(",", "") }.filterNot { YEAR.matches(it) } + counted).toSet(),
            percents = ofEvent.flatMapTo(HashSet()) { listOfNotNull(value(it), rangeStart(now, it)) },
            moves = ofPrice.mapNotNullTo(HashSet()) { value(it) },
            happening = happening,
            counts = counts,
            item = item(unnamed, counts, happening),
            places = places,
            sites = if (incident && !filing) sites(mark(text, names), names, text) else emptySet(),
            toll = if (happening == Happening.ACCIDENT) toll(text) else emptyMap(),
            ordinals = ordinals(noPeriods),
            authorities = words.filterTo(HashSet()) { it in NewsWords.AUTHORITIES },
            stage = STAGES.filter { (name, regex) -> (name != "planned" || happening == Happening.FUNDS) && regex.containsMatchIn(text) }
                .mapTo(HashSet()) { it.first },
            scope = SCOPE.findAll(text).mapTo(HashSet()) { it.value.lowercase(Locale.US) },
            listed = spans.zipWithNext().any { (a, b) -> a.symbol != b.symbol && LIST_GAP.matches(text.substring(a.end, b.start)) },
            others = OTHERS.containsMatchIn(text),
            changes = if (filing) emptyList() else PeopleAndDeals.changes(text, names),
            deal = if (filing) null else PeopleAndDeals.deal(text, spans, symbol),
            trade = if (filing) Trade.NONE else PeopleAndDeals.trade(text, spans),
            price = price,
            onResults = onResults,
            cause = if (filing) emptySet() else PeopleAndDeals.cause(unnamed, names),
            payout = if (happening != Happening.PAYOUT) null else Payout(found(PAID_OUT, text), found(PAYOUT_TYPE, text)),
            advice = ADVICE.containsMatchIn(text),
            title = title.trim().lowercase(Locale.US),
            direction = direction,
            forward = !filing && FORWARD.containsMatchIn(text),
            outcome = found.isNotEmpty() || PERCENT.containsMatchIn(text) || direction.isNotEmpty() || VERDICT.containsMatchIn(text),
            measures = MEASURES.filter { it.second.containsMatchIn(text) }.mapTo(HashSet()) { it.first },
            units = units(noPeriods, names),
            words = words,
            telling = words.filterNotTo(HashSet()) {
                NewsWords.isGeneral(it) || it in NUMBER_WORDS || it.all(Char::isDigit)
            },
            headline = tokens(text).toSet(),
            filing = filing,
            // "Stock jumps 4% as Q3 profit beats" tells of the stock.
            report = ResultHeadlines.isReport(title, detail) && !(price != null && onResults),
            alone = v.feedKind == FeedKind.NSE_BOARD_MEETING || v.feedKind == FeedKind.NSE_CORP_ACTION ||
                (!filing && (isReferencePage(title) || isBrokerCall(title, v.category))),
            about = AboutStock.of(v, symbol, lexicon),
        )
    }

    /** [Headline]'s words, and those of other scripts, which it passes over. */
    fun tokens(text: String): List<String> {
        val cut = text.take(READ_CHARS)
        if (cut.none { it.code > 0x24F && it.isLetter() }) return Headline.tokenize(cut)
        return Headline.tokenize(cut) + OTHER_SCRIPT.findAll(cut).map { it.value }.filter { word -> word.any { it.code > 0x24F } }
    }

    private fun found(regex: Regex, text: String) = regex.findAll(text).mapTo(HashSet()) { it.value.lowercase(Locale.US) }

    private fun value(percent: MatchResult) = percent.groupValues[1].replace(",", "").toDoubleOrNull()

    /** The 4 of "4-6%". */
    private fun rangeStart(text: String, percent: MatchResult) =
        RANGE_START.find(text.substring(0, percent.range.first))?.groupValues?.get(1)?.toDoubleOrNull()

    private fun counts(text: String): List<Count> = COUNT.findAll(text).mapNotNull { m ->
        val number = m.groupValues[1].replace(",", "").lowercase(Locale.US)
        if (YEAR.matches(number)) return@mapNotNull null
        val word = NUMBER_WORDS.indexOf(number)
        val all = tokens(m.groupValues[2]).map { NewsWords.SAME[it] ?: it }
        val measure = all.firstOrNull()?.takeIf { it in MEASURES_OF_LENGTH }
        val of = if (measure != null) setOf(measure) else all.filterNotTo(HashSet()) { saysLittle(it) }
        Count(if (word >= 0) "${word + 2}" else number, of, measure != null).takeIf { of.isNotEmpty() }
    }.toList()

    private fun saysLittle(word: String) = NewsWords.isGeneral(word) || word in NewsWords.FILLER || word in NewsWords.PLACES

    /** Read only when the headline opens with the move; "wins order, shares up 4%" is about the order. */
    private fun priceMove(marked: String, at: Long?): PriceMove? {
        val m = PRICE_MOVE.find(marked) ?: return null
        val before = marked.substring(0, m.range.first)
        if (WORD.findAll(before).count() > 4 || Happening.of(before) != null) return null
        // "Q3 results: stock jumps" is of the stock, "Q3 profit up 8%, stock jumps" of the profit.
        if (ON_RESULTS.containsMatchIn(before) && (OUTCOMES.any { it.containsMatchIn(before) } || amounts(before).isNotEmpty())) return null
        val ways = buildSet {
            if (ROSE.containsMatchIn(m.value)) add(true)
            if (FELL.containsMatchIn(m.value)) add(false)
        }
        return PriceMove(ways, at?.let(MarketClock::lastSession))
    }

    private fun orderers(text: String): List<Orderer> {
        val titleCase = WORD.findAll(text).map { it.value }.filter { it.length >= 4 }.toList().let { all -> all.count { it[0].isUpperCase() } * 10 > all.size * 7 }
        val before = NAMED_ORDER.findAll(text).mapNotNull { m ->
            val name = m.groupValues[1]
            // In a title all in capitals, or for "EPC order", only a known buyer or an acronym is a name.
            val sure = BUYERS.containsMatchIn(name) || WORD.findAll(name).any { it.value.length >= 3 && it.value.all(Char::isUpperCase) && it.value.lowercase(Locale.US) !in TECHNICAL }
            if (titleCase && !sure) null else name to sure
        }
        return (before + GIVES_ORDER.findAll(text).map { it.groupValues[1] to true }).mapNotNull { (name, sure) ->
            WORD.findAll(name).flatMap { tokens(it.value) }.filterNot { saysLittle(it) || it in TECHNICAL }.toList().takeIf { it.isNotEmpty() }?.let { Orderer(Customer.of(it), sure) }
        }.toList()
    }

    private fun sites(marked: String, names: List<IntRange>, text: String): Set<String> {
        val found = HashSet<String>()
        for (m in SITE.findAll(marked)) {
            val noun = m.groupValues[2].lowercase(Locale.US)
            // "Its systems" and "its servers" are one thing told two ways; the payroll system is a place of its own.
            if (!SYSTEM.matches(noun)) found += SITE_NOUNS.firstOrNull { it.second.matches(noun) }?.first ?: noun.removeSuffix("s")
            tokens(m.groupValues[1]).filterNotTo(found) { saysLittle(it) || it in NUMBER_WORDS || it.all(Char::isDigit) }
        }
        // "Acme Europe hit by": a part of the company with its own name.
        names.mapNotNull { NEXT_NAME.find(text.substring(it.last + 1))?.groupValues?.get(1)?.lowercase(Locale.US) }
            .filterTo(found) { it in NewsWords.PLACES || it in REGIONS }
        return found
    }

    private fun toll(text: String): Map<String, Int> {
        fun read(patterns: List<Regex>) = patterns.firstNotNullOfOrNull { it.find(text) }?.groupValues?.get(1)?.lowercase(Locale.US)
            ?.let { it.toIntOrNull() ?: if (it == "one") 1 else NUMBER_WORDS.indexOf(it) + 2 }
        return buildMap {
            (read(KILLED) ?: 0.takeIf { UNHURT.containsMatchIn(text) })?.let { put("killed", it) }
            (read(HURT) ?: 0.takeIf { UNHURT.containsMatchIn(text) })?.let { put("hurt", it) }
        }
    }

    private fun ordinals(text: String): Set<String> =
        (NTH.findAll(text).map { it.value } + WHICH_PART.findAll(text).map { m -> m.groupValues.drop(1).first { it.isNotEmpty() } })
            .mapTo(HashSet()) { word -> word.lowercase(Locale.US).let { w -> SAME_ORDINAL.firstOrNull { w in it }?.first() ?: w } }

    /** The words between "for" and what follows, and those right before "order", "bond" and the like. Before an order, capitals name the customer. */
    private fun item(text: String, counts: List<Count>, happening: Happening?): Set<String> {
        if (happening !in ITEMISED) return emptySet()
        val found = HashSet<String>()
        fun add(words: List<String>) = words.map { NewsWords.SAME[it] ?: it }.filterNotTo(found) { saysLittle(it) || it.all(Char::isDigit) }
        if (happening == Happening.ORDER) {
            counts.filterNot { it.measure }.forEach { found += it.of }
            FOR.findAll(text).forEach { add(tokens(it.groupValues[1].replace(CAPITALS, " "))) }
        }
        if (happening == Happening.STAKE) {
            (STAKE_IN.find(text) ?: TAKES.find(text))?.let { add(tokens(it.groupValues[1])) }
            return found
        }
        for (m in ITEM_HEAD.findAll(text)) {
            val before = WORD.findAll(text.substring(maxOf(0, m.range.first - 40), m.range.first).substringAfterLast(',')).map { it.value }.toList()
            add(before.takeLastWhile { w -> tokens(w).firstOrNull()?.let { !saysLittle(it) } == true && (happening != Happening.ORDER || !CAPITALS.matches(w)) }.takeLast(3).flatMap(::tokens))
        }
        return found
    }

    /** Capitals such as JLR, the name after the company's, or a word saying it is only a part. */
    private fun units(text: String, names: List<IntRange>): Set<String> {
        val plain = blank(text, names)
        val after = names.mapNotNull { name -> NEXT_NAME.find(text.substring(name.last + 1))?.groupValues?.get(1) }
        return (CAPITALS.findAll(plain).map { it.value } + after + PART.findAll(plain).map { it.value })
            .map { it.lowercase(Locale.US) }
            .filterNot { it in NewsWords.GENERAL || it in NewsWords.FILLER || it.removeSuffix("s") in NewsWords.GENERAL }
            .toSet()
    }

    fun isReferencePage(title: String): Boolean = REFERENCE.containsMatchIn(title)

    internal val referencePages: Regex get() = REFERENCE

    fun isBrokerCall(title: String, category: Category): Boolean =
        category == Category.PRICE_TARGET || TargetPrices.parse(title) != null ||
            (BROKER.containsMatchIn(title) && CALL.containsMatchIn(title))

    /** Every amount in [text], leaving out sizes of the company itself such as its order book or revenue. */
    fun money(text: String): List<Money> = amounts(text).filterNot { it.aside }.map { it.money }

    private class Found(val range: IntRange, val money: Money, val aside: Boolean)

    private fun amounts(text: String): List<Found> {
        val matches = ArrayList<Pair<IntRange, Money>>()
        fun add(range: IntRange, currency: Currency, low: String, high: String, unit: String) {
            if (matches.any { it.first.first <= range.last && range.first <= it.first.last }) return
            val scale = scale(unit)
            val a = (low.replace(",", "").toDoubleOrNull() ?: return) * scale
            val b = high.replace(",", "").toDoubleOrNull()?.times(scale) ?: a
            matches += range to Money(currency, minOf(a, b), maxOf(a, b))
        }
        for (m in PREFIXED.findAll(text)) {
            val (sign, low, high, unit) = m.destructured
            add(m.range, currency(sign), low, high, unit)
        }
        for (m in WORDED.findAll(text)) {
            val (low, high, unit, word) = m.destructured
            add(m.range, currency(word), low, high, unit)
        }
        for (m in CRORES.findAll(text)) {
            val (low, high, unit) = m.destructured
            add(m.range, Currency.INR, low, high, unit)
        }
        matches.sortBy { it.first.first }
        var from = 0
        return matches.map { (range, money) ->
            // Only the words since the amount before can describe this one.
            val before = text.substring(from, range.first)
            from = range.last + 1
            Found(range, money, ASIDE_BEFORE.containsMatchIn(before) || ASIDE_AFTER.containsMatchIn(text.substring(from)))
        }
    }

    private fun currency(sign: String): Currency = when (sign.lowercase(Locale.US)) {
        "$", "us$", "usd", "dollar", "dollars" -> Currency.USD
        "€", "euro", "euros" -> Currency.EUR
        "£", "pound", "pounds" -> Currency.GBP
        else -> Currency.INR
    }

    private fun scale(unit: String): Double {
        val u = unit.lowercase(Locale.US)
        return when {
            u.startsWith("lakh") && "crore" in u -> 1e12
            u.startsWith("thousand") && "crore" in u -> 1e10
            u.startsWith("cr") -> 1e7
            u.startsWith("lakh") -> 1e5
            u.startsWith("t") && u != "thousand" -> 1e12
            u == "thousand" -> 1e3
            u.startsWith("b") -> 1e9
            u.startsWith("m") -> 1e6
            else -> 1.0
        }
    }

    private fun periods(text: String): List<Pair<IntRange, Period>> {
        val found = ArrayList<Pair<IntRange, Period>>()
        for (m in QUARTER_NUMBER.findAll(text)) {
            val quarter = m.groupValues[1].toIntOrNull()
                ?: (ORDINALS.indexOf(m.groupValues[2].lowercase(Locale.US)) + 1)
            found += m.range to Period(quarter, m.groupValues[3].toIntOrNull()?.let { if (it < 100) 2000 + it else it })
        }
        for (regex in listOf(QUARTER_ENDED, MONTH_QUARTER)) {
            for (m in regex.findAll(text)) {
                val month = month(m.groupValues[1])
                if (month % 3 != 0) continue
                val year = m.groupValues[2].toIntOrNull()
                found += m.range to Period((month / 3 + 2) % 4 + 1, year?.let { if (month > 3) it + 1 else it })
            }
        }
        return found.sortedBy { it.first.first }
    }

    /** Each date or weekday; a date with a year also answers to its weekday. */
    private fun dates(text: String): List<Pair<IntRange, List<String>>> {
        val found = ArrayList<Pair<IntRange, List<String>>>()
        fun add(range: IntRange, day: Int, month: Int, year: Int?) {
            if (day !in 1..31 || month !in 1..12) return
            val weekday = year?.let { runCatching { LocalDate.of(it, month, day).dayOfWeek.name }.getOrNull() }
            found += range to listOfNotNull("$month-$day", weekday)
        }
        for (m in ISO_DATE.findAll(text)) add(m.range, m.groupValues[3].toInt(), m.groupValues[2].toInt(), m.groupValues[1].toInt())
        for (m in DAY_MONTH.findAll(text)) add(m.range, m.groupValues[1].toInt(), month(m.groupValues[2]), m.groupValues[3].toIntOrNull())
        for (m in MONTH_DAY.findAll(text)) add(m.range, m.groupValues[2].toInt(), month(m.groupValues[1]), m.groupValues[3].toIntOrNull())
        for (m in WEEKDAY.findAll(text)) found += m.range to listOf(m.value.uppercase(Locale.US))
        return found
    }

    private fun month(name: String): Int = MONTHS.indexOf(name.take(3).lowercase(Locale.US)) + 1

    private fun customer(text: String): Customer? {
        for (m in FROM.findAll(text)) {
            val after = text.substring(m.range.last + 1)
            val name = after.substring(0, CUSTOMER_END.find(after)?.range?.first ?: after.length)
            val all = WORD.findAll(name).map { it.value }.filterNot { it.equals("the", true) }.take(8).toList()
            if (all.isEmpty()) continue
            val words = all.map { it.lowercase(Locale.US) }
            val joined = words.filter { it != "of" && it != "and" }
            val telling = (joined - GENERIC).ifEmpty { joined }.toSet()
            val initials = listOf(joined, words).filter { it.size > 1 }.mapTo(HashSet()) { list -> list.joinToString("") { it.take(1) } }
            return Customer(telling, initials)
        }
        return null
    }

    /** [text] with each company's name as one run of bars, so that a pattern can ask for "a company". */
    private fun mark(text: String, names: List<IntRange>) = blank(text, names, '¦')

    private fun blank(text: String, ranges: List<IntRange>, with: Char = ' '): String {
        if (ranges.isEmpty()) return text
        val chars = text.toCharArray()
        for (range in ranges) for (i in range) chars[i] = with
        return String(chars)
    }

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private const val NUM = "(\\d+(?:,\\d+)*(?:\\.\\d+)?)"
    private const val RANGE = "(?:\\s?(?:-|–|to)\\s?(?:(?:rs\\.?|inr|₹|\\$)\\s?)?$NUM)?"
    private const val CRORE_UNIT = "(?:lakh[\\s-]+|thousand[\\s-]+)?crores?|cr"
    private const val UNIT = "$CRORE_UNIT|lakhs?|trillion|tn|billion|bn|million|mn|thousand|(?<=\\d)[bm]"

    private val PREFIXED = regex("(?<![a-z])(rs\\.?|inr|usd|us\\$|\\$|₹|€|£)\\s?$NUM$RANGE(?:[\\s-]*((?:$UNIT)(?![a-z])))?")
    private val WORDED = regex("(?<![\\w.,])$NUM$RANGE[\\s-]*(?:((?:$UNIT)(?![a-z]))[\\s-]*)?(rupees|dollars?|euros?|pounds)\\b")
    private val CRORES = regex("(?<![\\w.,])$NUM$RANGE[\\s-]*((?:$CRORE_UNIT))(?![a-z])")

    private const val OF_THE_COMPANY = "(?:order[\\s-]?book|market[\\s-]cap(?:itali[sz]ation)?|m-?cap|revenues?|turnover)"
    private val ASIDE_BEFORE = regex(
        "\\b$OF_THE_COMPANY\\b(?:\\s|:|-|\\d+(?:\\.\\d+)?\\s?(?:%|per ?cent)|\\b(?:is|at|of|to|now|stands?|stood|rises?|rose|up|down|" +
            "jumps?|grows?|grew|falls?|fell|climbs?|surges?|by|hits?|crosses|crossed|tops|reach(?:es)?|nearly|near|over|around|about|above|worth)\\b)*$",
    )
    private val ASIDE_AFTER = regex("^[\\s-]*(?:(?:in|of)\\s+)?$OF_THE_COMPANY\\b")

    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val ORDINALS = listOf("first", "second", "third", "fourth")

    // "May" must be capitalised: "may 5" is a verb and a count.
    private const val MONTH = "((?-i:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec|JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEP|OCT|NOV|DEC)" +
        "(?:uary|ruary|ch|il|e|y|ust|tember|t|ober|ember)?\\b)"
    private val ISO_DATE = regex("\\b(20\\d\\d)-(\\d\\d)-(\\d\\d)\\b")
    private val DAY_MONTH = regex("\\b(\\d{1,2})(?:st|nd|rd|th)?[\\s-]+$MONTH\\b(?:[\\s,-]+(20\\d\\d))?")
    private val MONTH_DAY = regex("\\b$MONTH[\\s-]+(\\d{1,2})(?:st|nd|rd|th)?(?![\\w%]|[.,]\\d)(?:[\\s,-]+(20\\d\\d))?")
    private val WEEKDAY = regex("\\b(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b")

    private val QUARTER_NUMBER = regex("\\b(?:q([1-4])|(first|second|third|fourth)[\\s-]quarter)(?:\\s?fy\\s?'?(\\d{4}|\\d{2}))?(?![a-z0-9])")
    private val MONTH_QUARTER = regex("\\b$MONTH(?:\\s+(20\\d\\d))?[\\s-]+quarter\\b")
    private val QUARTER_ENDED = regex(
        "\\bquarter\\s+end(?:ed|ing)\\s+(?:on\\s+)?(?:\\d{1,2}(?:st|nd|rd|th)?\\s+)?$MONTH(?:\\s+\\d{1,2}(?:st|nd|rd|th)?\\b)?(?:[\\s,]+(20\\d\\d))?",
    )

    private val FROM = regex("\\bfrom\\s+")
    private val CUSTOMER_END = regex("[,;:|?!()—–₹$\\d]|\\s-\\s|\\.(?:\\s|$)|\\b(?:for|worth|to|on|after|as|with|rs|inr)\\b")
    private val WORD = Regex("[A-Za-z]+")
    private val GENERIC = setOf(
        "india", "indian", "ministry", "government", "govt", "national", "state", "authority",
        "corporation", "corp", "department", "board", "company", "limited", "ltd", "s",
    )

    private val STANCES = listOf(
        Stance.DENIED to regex("\\b(?:den(?:y|ies|ied|ial)|refut\\w+|clarif\\w+|no plans?|no truth|rul(?:es?|ed|ing) out|baseless|fake)\\b"),
        Stance.OFF to regex(
            "\\b(?:cancel\\w*|scrap(?:s|ped)?|terminat\\w+|quash\\w*|sets? aside|call(?:s|ed|ing)? off)\\b|" +
                "\\blos(?:es?|t|ing)\\b.{0,40}\\b(?:order|contract|bid|deal)\\b",
        ),
        Stance.DONE to regex("\\b(?:complet(?:es|ed|ion)|conclud\\w+)\\b"),
        Stance.AGAIN to regex("\\b(?:(?:another|second|third)(?!(?:[\\s-]+[\\w-]+){0,2}[\\s-]+term\\b)|2nd|3rd|[4-9]th|fourth|fifth|fresh(?=.*\\b(?:orders?|contracts?|deals?|bonds?|funds?|attacks?|incidents?|bids?|penalty|loans?|fire|blaze|blast|accident|outage|glitch|breach)\\b)|repeat order)\\b"),
    )

    private val NEGATED = regex("\\bnot\\b(?!\\s+(?:only|just)\\b)|n['’]t\\b|\\b(?:never|cannot)\\b")
    private val ONCE_MORE = regex("\\b(?:again|once more|twice|repeat(?:ed)?|new\\s+(?:[\\w-]+\\s+)?(?:attack|cyber\\s?attack|incident|breach|outage|glitch|fire|blaze|blast|accident|theft|robbery))\\b")
    private val CITATION = regex(
        "\\b(?:regulations?|reg\\.|sections?|clauses?)\\s*\\d+[a-z]?(?:\\(\\w+\\))*(?:\\s*(?:,|and|&|read with)\\s*\\d+[a-z]?(?:\\(\\w+\\))*)*|" +
            "\\bsebi\\s*\\((?:listing|lodr)[^)]*\\)",
    )
    private val ROSE = regex(
        "(?<![-\\w])(?<!sets? )(?:up(?!-| to\\b)|rises?|rising|rose|gain(?:s|ed)?|jump(?:s|ed)?|surg(?:es?|ed)|climb(?:s|ed)?|recover(?:s|ed|ing)?|rebound(?:s|ed|ing)?|bounc(?:es?|ed|ing)|spik(?:es?|ed|ing)|in (?:the )?green|" +
            "(?:gain|jump|surg|climb|rally|soar|zoom|advanc)ing|rall(?:y|ies|ied)|soar(?:s|ed)?|zoom(?:s|ed)?|advanc(?:es|ed)|higher|increas(?:es?|ed)|hik(?:es?|ed)|rais(?:es?|ed)|beats?|upgrad\\w+)\\b",
    )
    private val FELL = regex(
        "(?<![-\\w])(?:down(?!-)|in (?:the )?red|dip(?:s|ped|ping)?|s[ia]nk(?:s|ing)?|nosediv(?:es?|ed|ing)|(?:dropp|slipp|slid|declin|slump|plung|tumbl|tank|crash)ing|falls?|falling|fell|drop(?:s|ped)?|slip(?:s|ped)?|slid(?:es?)?|declin(?:es?|ed)|slump(?:s|ed)?|" +
            "plung(?:es?|ed)|tumbl(?:es?|ed)|shed(?:s)?|tank(?:s|ed)?|crash(?:es|ed)?|lower(?:s|ed)?|cuts?|miss(?:es|ed)?(?! out)|downgrad\\w+)\\b",
    )
    private val FORWARD = regex(
        "\\b(?:preview|expect(?:ed|s)? to|expected|likely|seen|(?-i:may)|might|could|will|ahead of|tomorrow|next week|due|" +
            "to (?:report|announce|declare|post|release|consider)|results? (?:date|today))\\b",
    )
    private val VERDICT = regex("\\b(?:expands?|widens?|narrows?|doubles?|triples?|flat|steady|swings?|turns?)\\b")
    private val MEASURES = listOf(
        "profit" to regex("\\b(?:profit|pat)\\b"),
        "revenue" to regex("\\b(?:revenue|sales|income)\\b"),
        "ebitda" to regex("\\bebitda\\b"),
        "margin" to regex("\\bmargins?\\b"),
    )
    private val OUTCOMES = listOf(ROSE, FELL, VERDICT)
    private const val PERIODS = "(?:day|week|month|year|session)s?"
    private const val SOME = "(?:\\d+|a|one|two|three|four|five|six|seven|eight|nine|ten)"

    /** "In 10 days", "in two weeks". */
    private val SPELL = regex("\\b(?:in|over|for|within)\\s+(?:the\\s+)?(?:(?:last|past)\\s+)?$SOME[\\s-]+$PERIODS\\b")
    private const val MOVED = "(?:rise|rose|gain|jump|surge|climb|rall(?:y|ie)|soar|zoom|advance|up|fall|fell|drop|slip|slid|slide|decline|slump|plunge|tank|crash|" +
        "down|lower|higher|tumble|shed|lose|dip|sink|sank|add|recover|rebound|bounce|spike|nosedive|" +
        "ris(?=ing)|surg(?=ing)|slid(?=ing)|declin(?=ing)|plung(?=ing)|tumbl(?=ing)|dipp(?=ing)|dropp(?=ing)|slipp(?=ing)|rebound(?=ing))(?:s|d|ed|ped|ing)?"

    /** "Shares fall nearly 5%". */
    private const val PRICED = "\\b(?:shares?|stocks?|scrip)\\b[^,;:|?%]{0,30}?"
    private const val OF_A_STAKE = "(?!\\s+(?:stake|holding|equity|interest)\\b)"
    private val MOVE = regex("(?:$PRICED|¦\\s+)\\b$MOVED\\b[^,;:|?%\\d]{0,20}$NUM\\s?(?:%|per ?cent\\b)$OF_A_STAKE")

    /** The same without a figure; right after the name, "falls on" is of the price and "adds a unit" is not. */
    private val PRICE_MOVE = regex(
        "$PRICED\\b$MOVED\\b|¦\\s+$MOVED\\b(?=[^,;:|?%\\d]{0,20}$NUM\\s?(?:%|per ?cent\\b)$OF_A_STAKE|\\s+(?:on|after|as|amid|in|(?:mon|tues|wednes|thurs|fri)day)\\b)",
    )
    private val ON_RESULTS = regex("\\b(?:results?|profits?|earnings|revenues?|q[1-4](?:\\s?fy\\s?\\d+)?|pat|ebitda|margins?|quarter(?:ly)?)\\b")
    private val PAST_MOVE = regex(
        "\\b$MOVED\\b[^,;:|?%\\d]{0,20}$NUM\\s?(?:%|per ?cent\\b)\\s+(?:in\\s+(?:20\\d\\d|(?:the\\s+)?(?:(?:last|past)\\s+)?$SOME[\\s-]+$PERIODS)|this (?:year|month)|so far)\\b",
    )
    private val RANGE_START = Regex("(?<![\\w.,])(\\d+(?:\\.\\d+)?)\\s?%?\\s?(?:-|–|to)\\s?$")
    private val COUNT = regex("(?<![\\w.,])(\\d+(?:,\\d+)*|two|three|four|five|six|seven|eight|nine|ten)[\\s-]+((?:(?!(?:from|to|for|as|after|by|in|at|on|under|via|of|with|and|or|is|are)\\b)[a-z][a-z-]*\\s*){1,4})")
    private val MEASURES_OF_LENGTH = setOf("year", "month", "week", "day", "hour", "bp", "bps", "basi", "mw", "gw", "mwh", "km", "tonne", "acre", "month", "minute")
    private val ITEMISED = setOf(Happening.ORDER, Happening.FUNDS, Happening.RATING, Happening.RATES, Happening.STAKE)
    private val ITEM_HEAD = regex("\\b(?:orders?|contracts?|bonds?|ncds?|rates?)\\b")
    private const val PHRASE = "\\s+([^,;:|?!()—–]*?)(?=[,;:|?!()—–]|\\s-\\s|\\b(?:from|to|by|in|at|on|under|through|via|after|as|with|worth|over|of|for)\\b|$)"
    private val FOR = regex("\\b(?:for|to (?:supply|build|develop|deliver|provide|make))$PHRASE")
    private val STAKE_IN = regex("\\b(?:stake|holding|interest)\\s+in$PHRASE")
    private val TAKES = regex("\\b(?:acquir(?:e|es|ed|ing)|(?:acquisition|takeover) of|take ?over|buys?(?:\\s+of)?|merger? with)$PHRASE")
    private val SOMEWHERE = Regex("\\b(?:in|at|In|At) ([A-Z][a-z]+)\\b")
    private val LIST_GAP = regex("(?:['’]s)?\\s*(?:,|&|/|\\band\\b|\\bvs\\b|,\\s*and\\b)\\s*")
    private val OTHERS = regex("(?:\\band|&)\\s+(?:(?:$SOME|many|several|some)\\s+)?(?:others?|more)\\b")
    private val PAID_OUT = regex("\\b(?:dividend|bonus|buyback)\\b")
    private val PAYOUT_TYPE = regex("\\b(?:interim|final|special)\\b")
    private val SCOPE = regex("\\b(?:overseas|foreign|abroad|insurer|subsidiary|subsidiaries)\\b")
    private val ADVICE = regex("\\b(?:precautions?|tips?|how to|should know|things to|explained|explainer)\\b")
    private val BUYERS = regex("\\b(?:navy|army|air force|coast guard|railways?|metro|ministry)\\b")

    /** Capitals before an order that say what is ordered. */
    private val TECHNICAL = "epc led ev bess amc hvdc mw gw kv it ai ups scada gis ltd psu pvc lng lpg opc mdo ham bot om ro us uk".split(' ').toSet()
    // One space, as an amount left out leaves many.
    private val NAMED_ORDER = Regex("((?:\\b[A-Z][\\w&.-]*\\s){1,4})(?i:orders?|contracts?)\\b")
    private val GIVES_ORDER = Regex("((?:\\b[A-Z][\\w&.-]*\\s+){1,4})(?i:picks|awards|places|selects|chooses|hands)\\b")

    private val SITE_NOUNS = listOf(
        "unit" to regex("plants?|factor(?:y|ies)|units?|works|mills?|facilit(?:y|ies)|arm|subsidiary|division"),
        "warehouse" to regex("warehouses?|godowns?"),
        "mine" to regex("mines?|collier(?:y|ies)"),
        "refinery" to regex("refiner(?:y|ies)"),
        "branch" to regex("branch(?:es)?"),
        "office" to regex("offices?|headquarters"),
    )
    private val SITE = regex(
        "(?:\\b(?:at|in|of|near|inside|on|hits?|the|a|an|its)|¦(?:['’]s)?)\\s+((?:[\\w.-]+\\s+){0,3}?)(plants?|factor(?:y|ies)|units?|works|mills?|facilit(?:y|ies)|arm|" +
            "subsidiary|division|warehouses?|godowns?|hospitals?|mines?|collier(?:y|ies)|refiner(?:y|ies)|furnace|workshops?|depots?|yards?|sheds?|substations?|" +
            "terminals?|towers?|branch(?:es)?|offices?|headquarters|canteens?|hostels?|showrooms?|stores?|trains?|bus|ship|tanker|rig|pipeline|apps?|website|portal|" +
            "data cent(?:re|er)s?|colony|systems?|servers?|networks?|databases?)\\b",
    )
    private val SYSTEM = regex("systems?|servers?|networks?|databases?")
    private val REGIONS = setOf("us", "uk", "europe", "asia", "americas", "overseas")
    private const val HOW_MANY = "(\\d{1,4}|one|two|three|four|five|six|seven|eight|nine|ten)"
    private const val PEOPLE = "\\s+(?:(?!(?:and|killed|dead|injured|hurt)\\b)[a-z][a-z-]*\\s+){0,3}?"
    private const val AT_LEAST = "\\s+(?:at least |nearly |over |about )?"
    private val KILLED = listOf(
        regex("\\b$HOW_MANY$PEOPLE(?:killed|dead|die[sd]?)\\b"), regex("\\b(?:kills?|killed|killing|claims?|claimed)$AT_LEAST$HOW_MANY\\b"), regex("\\btoll\\b\\D{0,15}\\b$HOW_MANY\\b"),
    )
    private val HURT = listOf(
        regex("\\b$HOW_MANY$PEOPLE(?:injured|hurt|wounded|hospitali[sz]ed)\\b"), regex("\\b(?:injur(?:es?|ed|ing)|hurts?|wound(?:s|ed))$AT_LEAST$HOW_MANY\\b"),
    )
    private val UNHURT = regex("\\bno (?:casualt(?:y|ies)|injur(?:y|ies)|one (?:hurt|injured))\\b")

    private const val NTH_WORD = "second|2nd|third|3rd|fourth|4th|fifth|5th|sixth|6th|seventh|7th|eighth|8th|ninth|9th"
    private val NTH = regex("\\b(?:$NTH_WORD)\\b(?![\\s-]+(?:half|part(?:y|ies)|largest|biggest)\\b)")
    private const val PORTION = "(?:tranche|instal?ment|phase|batch|lot|round|leg|stage|part)"
    private val WHICH_PART = regex("\\b(first|1st|initial|final|last|remaining)\\s+(?:[\\w-]+\\s+){0,2}?$PORTION\\b|\\b$PORTION[\\s-](\\d{1,2}|i{1,3}|iv|v)\\b")
    private val SAME_ORDINAL = listOf(
        listOf("1", "first", "1st", "initial", "i"), listOf("2", "second", "2nd", "ii"), listOf("3", "third", "3rd", "iii"), listOf("4", "fourth", "4th", "iv"),
        listOf("5", "fifth", "5th", "v"), listOf("6", "sixth", "6th"), listOf("7", "seventh", "7th"), listOf("8", "eighth", "8th"), listOf("9", "ninth", "9th"),
        listOf("final", "last", "remaining"),
    )
    private val STAGES = listOf(
        "planned" to regex("\\b(?:to (?:raise|tap|issue|sell|float|launch|re-?enter)|eye(?:s|ing)?|plan(?:s|ning)?|set to|consider\\w*|may|mull\\w*|seeks?|propos\\w+)\\b"),
        "contested" to regex("\\b(?:challeng\\w+|appeal\\w*|contest\\w*|sues?|lawsuit|petition|court|tribunal)\\b"),
        "examined" to regex("\\b(?:prob(?:e|es|ing)|investigat\\w+|audit\\w*|arrest\\w*|show[\\s-]cause|seeks? (?:report|details)|gives? details|summon\\w*|police|fir|complaints?)\\b"),
        "bid" to regex("\\b(?:lowest bidder|l1|bid(?:s|ding)? for|(?:over)?subscri\\w+)\\b"),
        "paid" to regex("\\b(?:credited|(?<!be )paid|disburse\\w*|payment)\\b"),
        "ex" to regex("\\bex-(?:dividend|bonus|date)\\b"),
        "withdrawn" to regex("\\b(?:withdr[ae]w\\w*|revok\\w+)\\b"),
        "cleared" to regex(
            "\\b(?:${NewsWords.AUTHORITIES.joinToString("|")}|shareholders?|lenders|creditors)\\b.{0,30}?\\b(?:approv\\w*|clear\\w*|nod|allows?|back(?:s|ed)?|reject\\w*|vote\\w*)\\b",
        ),
        "passed" to regex("\\b(?:pass(?:es|ed)|enact(?:s|ed)|notif(?:ies|ied))\\b"),
        "restored" to regex("\\b(?:restor(?:es|ed)|resum(?:e|es|ed)|back online|recover(?:s|ed))\\b"),
        "delivered" to regex("\\b(?:deliver(?:s|ed|ing)|(?:hands?|handed|handing) over|induct(?:s|ed|ion)|dispatch(?:es|ed)|ship(?:s|ped)|supplied|(?:receives?|takes?) delivery|commission(?:s|ed)|flag(?:s|ged)? off|roll(?:s|ed)? out|begins?|starts?|repa(?:ys|id)|redeem\\w*)\\b"),
    )
    private val CAPITALS = Regex("\\b[A-Z]{2,}\\b")
    private val NEXT_NAME = Regex("^(?:['’]s)?\\s+([A-Z][A-Za-z]+)")
    private val PART = regex("\\b(?:arm|unit|subsidiary|division)\\b")
    private val OTHER_SCRIPT = Regex("[\\p{L}\\p{M}\\p{Nd}]+")
    private val NUMBER_WORDS = listOf("two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")
    private val NUMBER_WORD = regex("\\b(?:two|three|four|five|six|seven|eight|nine|ten)\\b")

    private val PERCENT = regex("$NUM\\s?(?:%|per ?cent\\b|pct\\b)")
    private val NUMBER = Regex("(?<![A-Za-z0-9.,])\\d+(?:,\\d+)*(?:\\.\\d+)?(?![0-9])")
    private val YEAR = Regex("(?:19|20)\\d\\d")

    private val REFERENCE = regex(
        "(?:share|stock) price (?:today|live)|seasonal returns|chartbild|\\bchart (?:von|by)\\b|(?:share|stock) (?:price )?charts?\\b|live charts?\\b|\\bfinancials\\s*:|income statement|" +
            "news by .+ on tradingview|price prediction|\\b(?:target|prediction)s?\\b.{0,12}\\b20(?:2[7-9]|[3-9]\\d)\\b|" +
            "recruitment|\\b(?:clerk|po|so|officer) exam\\b|\\bexam (?:date|pattern|result|centre|syllabus)|admit card|interview schedule|index explained",
    )
    private val BROKER = regex(
        "\\b(?:motilal oswal|mofsl|jefferies|clsa|citi|citigroup|kotak (?:securities|institutional)|morgan stanley|goldman|" +
            "jp ?morgan|nomura|macquarie|ubs|bernstein|hsbc|nuvama|icici securities|hdfc securities|axis securities|emkay|" +
            "prabhudas|anand rathi|antique|elara|investec|bofa|sharekhan|geojit)\\b",
    )
    private val CALL = regex(
        "\\b(?:buy|sell|hold|add|reduce|neutral|overweight|underweight|outperform|underperform|accumulate|equal.?weight|" +
            "target|upside|downside|coverage)\\b",
    )
}
