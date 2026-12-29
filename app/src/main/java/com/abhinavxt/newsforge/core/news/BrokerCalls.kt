package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.quote.BrokerTarget
import com.abhinavxt.newsforge.core.quote.TargetConsensus
import com.abhinavxt.newsforge.core.quote.TargetPrices
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import com.abhinavxt.newsforge.core.tag.SymbolSpan
import java.time.Instant
import java.time.LocalDate

enum class Rating { BUY, HOLD, SELL }

/** Why a call's target is not in the range. */
enum class LeftOut(val words: String) {
    FAR("far from the price now"),
    SPLIT("from before a split or bonus"),
    OLD("given over 4 months ago"),
}

/**
 * One broker's opinion of the stock, with every headline that told it, newest first.
 * [broker] is null when none is named, and [BrokerCalls.SEVERAL] when several share one call.
 */
data class BrokerCall(
    val broker: String?,
    val rating: Rating?,
    val target: Double?,
    /** Null for a web story without a date. */
    val at: Long?,
    val versions: List<NewsVersion>,
    /** When [target] was given: earlier than [at] where a later call repeated the stance alone. */
    val targetAt: Long? = if (target == null) null else at,
    /** Its headline speaks of a target, a figure or a changed view that could not be read; no older target outlives it. */
    val unread: Boolean = false,
    /** What was moved, in the letters of [BrokerCalls]: target up or down, upgrade, downgrade, other. */
    internal val moves: Set<Char> = emptySet(),
    /** Set on the calls that count, when the last price is known. */
    val leftOut: LeftOut? = null,
)

data class BrokerView(
    /** The calls that count: the newest of each broker, no older than [TargetPrices.MAX_AGE_MS]. */
    val calls: List<BrokerCall>,
    /** Replaced by a newer call of the same broker. */
    val earlier: List<BrokerCall>,
    /** Too old or undated; never counted. */
    val older: List<BrokerCall>,
    /** The targets of [calls] that count: what every screen's range is to be worked out from. */
    val notes: List<BrokerTarget>,
    val consensus: TargetConsensus?,
) {
    fun count(rating: Rating): Int = calls.count { it.rating == rating }

    /** The stories the card holds; the rest stay in the dated list. */
    val versionIds: Set<String> = (calls + earlier + older).flatMapTo(HashSet()) { c -> c.versions.map { it.id } }
}

/**
 * Reads broker, stance and target from headlines. A missing figure is better than a wrong one, so a
 * target is taken only from a headline of a few plain shapes with no word left over.
 *
 * A target counts in the range only when it is between half and twice the last price and was given
 * on or after the latest split or bonus. The call itself is listed either way.
 */
object BrokerCalls {

    const val SEVERAL = "Several brokers"

    private const val DAY = 24L * 60 * 60 * 1000
    private const val SAME_TARGET_MS = 7 * DAY
    private const val NO_SECOND_TARGET_MS = 3 * DAY

    /** A headline naming this many companies is a round-up. */
    private const val ROUND_UP = 4
    private const val READ_CHARS = 300

    /** A target outside this share of the last price is a misreading, or from before the shares changed. */
    private const val LOWEST = 0.5
    private const val HIGHEST = 2.0

    /**
     * @param found targets searched for on the web, read again here like any other headline.
     * @param lastPrice the stock's last price; without one there are calls but no range.
     * @param exDates ex-dates of its splits and bonuses.
     */
    fun of(
        versions: List<NewsVersion>,
        symbol: String,
        nowMillis: Long,
        found: List<BrokerTarget> = emptyList(),
        lexicon: SymbolLexicon = SeedSymbols.LEXICON,
        lastPrice: Double? = null,
        exDates: List<LocalDate> = emptyList(),
    ): BrokerView {
        val all = versions + found.map { web(it) }
        val read = all.distinctBy { it.id }
            .filterNot { it.feedKind.isNse }
            .flatMap { v -> read(v, symbol, lexicon) }
            // Fixed order, so shuffled input gives the same answer.
            .sortedWith(compareByDescending<BrokerCall> { it.at ?: Long.MIN_VALUE }.thenBy { it.versions.first().id }.thenBy { it.broker })

        val merged = ArrayList<BrokerCall>()
        // Named first, so an unnamed copy can find the call it repeats.
        for (call in read.filter { it.broker != null } + read.filter { it.broker == null }) {
            // A broker's call is held against its next one alone: nothing joins across a view that came between.
            val i = if (call.broker == null) merged.indexOfFirst { repeats(it, call) } else merged.indexOfLast { it.broker == call.broker }.takeIf { it >= 0 && repeats(merged[it], call) } ?: -1
            if (i < 0) merged += call else merged[i] = join(merged[i], call)
        }
        merged.sortByDescending { it.at ?: Long.MIN_VALUE }

        val (fresh, older) = merged.partition { it.at != null && nowMillis - it.at <= TargetPrices.MAX_AGE_MS }
        val spoken = HashSet<String>()
        val current = ArrayList<BrokerCall>()
        val earlier = ArrayList<BrokerCall>()
        for (call in fresh) {
            val houses = houses(call)
            if (houses.any { it in spoken }) earlier += call else current += call
            spoken += houses
        }
        val today = day(nowMillis)
        val restated = exDates.filter { it <= today }.maxOrNull()
        val calls = current.map { carried(it, earlier) }.map { call ->
            val price = call.target
            val givenAt = call.targetAt
            if (price == null || givenAt == null || lastPrice == null) return@map call
            val why = when {
                // An old figure told again after the shares changed is still the old figure.
                restated != null && (day(givenAt) < restated || read.any { it.target == price && it.at != null && day(it.at) < restated && sameCaller(it, call) }) -> LeftOut.SPLIT
                price !in lastPrice * LOWEST..lastPrice * HIGHEST -> LeftOut.FAR
                nowMillis - givenAt > TargetPrices.MAX_AGE_MS -> LeftOut.OLD
                else -> null
            }
            call.copy(leftOut = why)
        }
        val notes = calls.mapNotNull { call ->
            val price = call.target ?: return@mapNotNull null
            val givenAt = call.targetAt ?: return@mapNotNull null
            if (lastPrice == null || call.leftOut != null) return@mapNotNull null
            val told = call.versions.first()
            BrokerTarget(price, givenAt, told.source, told.title, told.link)
        }
        // Repeats are already one call, so two brokers at one price are two.
        return BrokerView(calls, earlier, older, notes, TargetPrices.consensus(notes, nowMillis, foldCopies = false))
    }

    private fun day(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    private fun houses(call: BrokerCall): List<String> = when (call.broker) {
        null -> emptyList()
        SEVERAL -> call.versions.flatMap { v -> BrokerHouses.mentions(v.title.take(READ_CHARS)).map { it.name } }.distinct()
        else -> listOf(call.broker)
    }

    private fun sameCaller(a: BrokerCall, b: BrokerCall): Boolean {
        val houses = houses(a)
        return houses.isEmpty() || b.broker == null || houses(b).any { it in houses }
    }

    /** A call that only repeats the broker's stance keeps the target it gave with that stance. */
    private fun carried(call: BrokerCall, earlier: List<BrokerCall>): BrokerCall {
        if (call.target != null || call.unread || call.broker == null || call.broker == SEVERAL) return call
        for (old in earlier.filter { it.broker == call.broker }) {
            if (old.rating != call.rating || old.unread) break
            if (old.target != null) return call.copy(target = old.target, targetAt = old.targetAt)
        }
        return call
    }

    private fun web(t: BrokerTarget) = NewsVersion(
        id = t.link.ifEmpty { t.title }, clusterId = null, title = t.title, detail = null, source = t.source,
        link = t.link, at = t.publishedAt, category = Category.PRICE_TARGET, tier = SourceTier.AGGREGATOR,
        feedKind = FeedKind.RSS, named = emptyList(), tags = emptyList(), read = false, saved = false,
    )

    private fun repeats(a: BrokerCall, b: BrokerCall): Boolean {
        val gap = if (a.at == null || b.at == null) return false else kotlin.math.abs(a.at - b.at)
        if (a.rating != null && b.rating != null && a.rating != b.rating) return false
        if (a.broker != b.broker) {
            if (b.broker != null || gap > SAME_TARGET_MS) return false
            return if (b.target != null) a.target == b.target else a.rating == b.rating && sameStory(a, b)
        }
        // "Cuts target" days after "target cut to Rs 900" is the same cut, told without its figure.
        if (a.broker != null && a.broker == b.broker && gap <= SAME_TARGET_MS && (retells(a, b) || retells(b, a))) return true
        // Otherwise a target older than a change that gave none is the view that was left behind.
        if (a.unread && b.target != null && b.targetAt!! < a.at) return false
        if (b.unread && a.target != null && a.targetAt!! < b.at) return false
        val sameTarget = a.target != null && a.target == b.target && gap <= SAME_TARGET_MS
        if (a.target != null && b.target != null) return sameTarget
        // Unnamed calls may be anybody's: only the same words of advice join.
        if (a.broker == null && (a.rating == null || a.rating != b.rating)) return false
        return gap <= NO_SECOND_TARGET_MS
    }

    /** An unnamed copy of a named call: it holds the same figure, or one headline is the other cut short. */
    private fun sameStory(named: BrokerCall, unnamed: BrokerCall): Boolean = unnamed.versions.any { v ->
        val title = plainWords(v.title)
        FIGURE_ALONE.findAll(v.title).any { named.target != null && price(it.groupValues[1]) == named.target } ||
            named.versions.any { w -> plainWords(w.title).let { it.startsWith(title) || title.startsWith(it) } }
    }

    private fun plainWords(title: String) = title.lowercase().replace(NOT_WORDS, " ").trim()

    private fun retells(later: BrokerCall, first: BrokerCall) =
        later.unread && later.moves.isNotEmpty() && later.at!! >= first.at!! && first.moves.containsAll(later.moves)

    private fun join(a: BrokerCall, b: BrokerCall): BrokerCall {
        val given = listOf(a, b).filter { it.target != null }.maxByOrNull { it.targetAt!! }
        return BrokerCall(
            broker = a.broker,
            rating = a.rating ?: b.rating,
            target = given?.target,
            at = maxOf(a.at!!, b.at!!),
            versions = (a.versions + b.versions).distinctBy { it.id }.sortedByDescending { it.at },
            targetAt = given?.targetAt,
            unread = given == null && (a.unread || b.unread),
            // One that is no copy makes the two together none.
            moves = if (listOf(a, b).any { it.unread && it.moves.isEmpty() }) emptySet() else a.moves + b.moves,
        )
    }

    /**
     * What one headline says of [symbol]. The headline is put into one letter a word ([WORDS]), and read only
     * where the letters fit a shape. A word nobody foresaw is an x, which no shape of a target has.
     */
    private fun read(v: NewsVersion, symbol: String, lexicon: SymbolLexicon): List<BrokerCall> {
        // Longer text overflows the stack of the patterns, and says nothing more.
        val title = withoutOutlet(v.title.take(READ_CHARS), v.source)
        if (IPO.containsMatchIn(title)) return emptyList()
        val line = Line.of(title, symbol, lexicon) ?: return emptyList()
        val said = line.pairs() ?: line.withdrawn() ?: line.target()?.let { listOf(it) } ?: line.stances()
        val missed = line.speaksOfTarget && said.all { it.target == null }
        return said.map {
            val unread = it.target == null && (missed || it.withdrawn || it.moves.isNotEmpty())
            // With a figure of its own that was not read, it is no copy of an earlier move.
            val moves = if (it.target != null) it.moves else if (line.hasFigure) emptySet() else it.moves + line.targetMoves
            BrokerCall(it.broker, it.rating, it.target, v.at, listOf(v), unread = unread, moves = moves)
        }
    }

    private class Said(val broker: String?, val rating: Rating?, val target: Double?, val moves: Set<Char>, val withdrawn: Boolean = false)

    private class Word(val letter: Char, val text: String, val range: IntRange, val house: String? = null)

    private class Line(private val words: List<Word>, sideFigure: Boolean) {

        private val s = words.joinToString("") { it.letter.toString() }

        val hasFigure = sideFigure || 'R' in s
        val speaksOfTarget = hasFigure || 'T' in s

        /** How the only broker named moves the stock's target, wherever the headline says so. */
        val targetMoves: Set<Char> = if (words.mapNotNull { it.house }.distinct().size > 1) emptySet() else TARGET_MOVES.findAll(s).map { it.value[0] }.toSet()

        /** The one figure told as a target, where the whole headline is accounted for. */
        fun target(): Said? {
            val m = TARGET.firstNotNullOfOrNull { it.matchEntire(s) } ?: return null
            val shape = m.groups[1]!!
            val free = m.groupValues[2]
            // Loose words may follow only a broker who does something in so many words.
            if (free.isNotEmpty() && !(ACTIVE.containsMatchIn(shape.value) && CALLER.containsMatchIn(shape.value))) return null
            // "Raises SBI target to Rs 900 on loan growth", but not "SBI: sets Rs 900 target on Acme".
            if (free.startsWith('o') && (shape.value.startsWith('S') || !MOVES_TARGET.containsMatchIn(shape.value))) return null
            val said = said(shape.range) ?: return null
            // Without a broker or a stance it must at least say that it is a price.
            val price = words.slice(shape.range).any { it.letter == 'T' && !TARGETS.matches(it.text) }
            return said.takeIf { it.target != null && (price || CALLER.containsMatchIn(shape.value) || it.rating != null) }
        }

        /** "Citi at Rs 900, Jefferies at Rs 1,000": each broker with its own words, or nothing is paired. */
        fun pairs(): List<Said>? {
            val m = PAIRS.matchEntire(s) ?: return null
            if ('R' in m.value && 'T' !in m.value) return null
            val calls = ITEM.findAll(s, m.groups[1]!!.range.first).toList().map { said(it.range) ?: return null }
            return calls.takeIf { it.map { c -> c.broker }.distinct().size == it.size }
        }

        /** A view taken back, by the only broker named and of the only company. */
        fun withdrawn(): List<Said>? {
            if (!WITHDRAWN.containsMatchIn(s) || 'S' !in s || 'O' in s || 'X' in s) return null
            val house = words.mapNotNull { it.house }.distinct().singleOrNull() ?: return null
            return listOf(Said(house, null, null, emptySet(), withdrawn = true))
        }

        /** Read more loosely than a target: the words around it may be anything, but broker, stance and stock must touch. */
        fun stances(): List<Said> {
            val direct = (STANCE.flatMap { r -> r.findAll(s).map { it.groups[1]!!.range } }).mapNotNull { said(it) }
            val ordered = ORDER.findAll(s).mapNotNull { said(it.groups[1]!!.range) }.map { o ->
                val first = words.first().house?.takeIf { OPENS.containsMatchIn(s) && words.mapNotNull { w -> w.house }.distinct().size == 1 }
                Said(o.broker ?: first, o.rating, null, o.moves)
            }
            val all = (direct + ordered).filter { it.rating != null || it.broker != null }
                .filter { it.broker != null || 'A' in s || 'T' in s || words.any { w -> w.text.contains("weight", true) } }
            val named = all.filter { it.broker != null }.ifEmpty { all }
            return named.groupBy { it.broker }.mapNotNull { (broker, said) ->
                val ratings = said.mapNotNull { it.rating }.distinct()
                if (ratings.size > 1) null else Said(broker, ratings.firstOrNull(), null, said.flatMapTo(HashSet()) { it.moves })
            }
        }

        /** The broker, stance and figure among the words of a shape; null when there are two of either. */
        private fun said(range: IntRange): Said? {
            fun now(letter: Char) = range.filter { s[it] == letter && s.getOrNull(it - 1) !in BEFORE_OLD && s.getOrNull(it + 1) != 'e' }
            val ratings = now('K').map { rating(words[it].text) }.distinct()
            val prices = now('R').map { price(words[it].text) }.distinct()
            if (ratings.size > 1 || prices.size > 1) return null
            val houses = words.slice(range).mapNotNull { it.house }.distinct()
            val shape = s.substring(range).replace(REGRADES) { if (it.value[0] == 'U') "G" else "W" }
            return Said(if (houses.size > 1) SEVERAL else houses.firstOrNull(), ratings.firstOrNull(), prices.firstOrNull(), shape.filter { it in "UDNGW" }.toSet())
        }

        companion object {

            /** Null when the headline does not name the stock, or is a round-up. */
            fun of(title: String, symbol: String, lexicon: SymbolLexicon): Line? {
                val (own, brokers) = BrokerHouses.mentions(title).partition { symbol in BrokerHouses.symbols(it.name) || symbol in lexicon.match(title.substring(it.range)) }
                val spans = lexicon.spans(blank(title, (own + brokers).map { it.range })) + own.map { SymbolSpan(it.range.first, it.range.last + 1, symbol) }
                if (spans.none { it.symbol == symbol } || spans.map { it.symbol }.distinct().size >= ROUND_UP) return null
                // "Motilal Oswal: Buy, target Rs 900" on its own page is as likely the house speaking of
                // another share, so there someone else must be named.
                if (brokers.isEmpty() && own.any { symbol in BrokerHouses.symbols(it.name) } && spans.all { it.symbol == symbol }) return null

                val words = ArrayList<Word>()
                var sideFigure = false
                var at = 0
                while (at < title.length) {
                    val broker = brokers.firstOrNull { it.range.first == at }
                    val span = spans.firstOrNull { it.start == at && it.symbol == symbol } ?: spans.firstOrNull { it.start == at }
                    val house = own.firstOrNull { it.range.first == at }
                    val word = when {
                        // On its own page a broker's longer legal name is the stock too.
                        house != null -> named(title, 'S', at, HOUSE_END.matchAt(title, house.range.last + 1)?.range?.last?.plus(1) ?: (house.range.last + 1), STOCK_END, null)
                        broker != null -> named(title, 'B', at, broker.range.last + 1, HOUSE_END, broker.name)
                        span != null -> named(title, if (span.symbol == symbol) 'S' else 'O', at, span.end, STOCK_END, null)
                        else -> plain(title, at)
                    }
                    at = word.range.last + 1
                    if (word.letter == 'L') sideFigure = true
                    // A stop loss or a bull case has its own figure: it goes, with the comma before it.
                    if (word.letter == 'L' && words.lastOrNull()?.letter in SEPARATORS) words.removeAt(words.lastIndex)
                    if (word.letter !in SKIPPED) words += word
                }
                // "SBI Cards", "SBI-backed": another company, whether or not the lexicon knows it.
                for (i in words.indices) {
                    val next = words.getOrNull(i + 1) ?: continue
                    if (words[i].letter == 'S' && next.letter == 'X' && title.substring(words[i].range.last + 1, next.range.first).isBlank()) {
                        words[i] = Word('X', words[i].text, words[i].range)
                    }
                }
                return Line(words, sideFigure).takeIf { 'S' in it.s }
            }

            private fun named(title: String, letter: Char, from: Int, end: Int, more: Regex, house: String?): Word {
                val to = more.matchAt(title, end)?.range?.last?.plus(1) ?: end
                val text = title.substring(from, to)
                val hyphened = title.getOrNull(from - 1) == '-' || HYPHENED.matchesAt(title, to)
                val other = hyphened || (house != null && SHARES.matchesAt(title, to)) || text.lowercase() in UNLISTED
                return Word(if (other) 'X' else letter, text, from until to, house.takeIf { !other })
            }

            private fun plain(title: String, at: Int): Word {
                for ((letter, regex) in WORDS) {
                    val m = regex.matchAt(title, at) ?: continue
                    return Word(letter, if (letter == 'R') m.groupValues[1] else m.value, m.range)
                }
                val m = UNKNOWN.matchAt(title, at) ?: return Word('x', title.substring(at, at + 1), at..at)
                val name = m.value[0].isUpperCase() && m.value.lowercase().substringBefore('\'').substringBefore('’') !in ORDINARY
                return Word(if (name) 'X' else 'x', m.value, m.range)
            }
        }
    }

    private fun rating(text: String): Rating = when {
        BUYS.containsMatchIn(text) -> Rating.BUY
        SELLS.containsMatchIn(text) -> Rating.SELL
        else -> Rating.HOLD
    }

    private fun price(figure: String): Double? = figure.replace(",", "").toDoubleOrNull()?.takeIf { it in 1.0..500_000.0 }

    private fun withoutOutlet(title: String, source: String): String {
        val cut = OUTLET.find(title) ?: return title
        return if (source.isNotBlank() && cut.groupValues[1].trim().equals(source.trim(), true)) title.substring(0, cut.range.first) else title
    }

    private fun blank(text: String, ranges: List<IntRange>): String {
        val out = StringBuilder(text)
        for (r in ranges) for (i in r) out[i] = ' '
        return out.toString()
    }

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private val OUTLET = Regex("\\s[-|–—]\\s([^-|–—]+)$")
    private val IPO = regex("\\bipos?\\b")
    private val BUYS = regex("buy|add|accumulate|outperform|overweight")
    private val SELLS = regex("sell|reduce|underperform|underweight")

    // The words, each kind under its letter. S is the stock, O another company, B a broker, x any other
    // word and X one that may be a name.

    private const val AMOUNT = "(?:rs\\.?|inr|₹)\\s*([0-9]+(?:,[0-9]+)*(?:\\.[0-9]+)?)(?![0-9])(?:/-)?(?:\\s*(?:per share|a share|apiece)\\b)?"
    private const val PERCENT = "[0-9]+(?:\\.[0-9]+)?\\s*(?:%|per ?cent\\b)"
    private const val STANCE_WORD = "buy|add|accumulate|outperform|overweight|hold|neutral|equal[- ]?weight|sell|reduce|underperform|underweight"

    /** "After Q3 update", "on strong Q3 results": when the call was made, which names nobody and moves no figure. */
    private const val OCCASION = "(?:after|post|following|on|amid|before|ahead of)\\s+(?:(?:its|the)\\s+)?" +
        "(?:(?:strong|weak|good|poor|solid|soft|robust|healthy|steady|muted|mixed|better|upbeat)\\s+)?" +
        "(?:(?:q[1-4]|fy[0-9]{2,4}|q[1-4]\\s?fy[0-9]{2,4}|quarterly|annual)\\s+)?(?:results?|earnings|update|numbers|show)\\b"

    private val FIGURE_ALONE = regex(AMOUNT)
    private val NOT_WORDS = Regex("[^a-z0-9]+")

    private val WORDS: List<Pair<Char, Regex>> = listOf(
        ' ' to "\\s+(?![-–—]\\s)|['’]s\\b|['’‘\"“”()]",
        ' ' to "^$OCCASION\\s*[,;:]|(?:,\\s+)?$OCCASION(?=\\s*(?:$|[;|]))|$OCCASION",
        'R' to AMOUNT,
        'L' to "(?:stop[- ]?loss|sl|(?:bull|bear)[- ]case)\\b(?:\\s+(?:target|price|of|at))*:?\\s*$AMOUNT",
        'u' to "(?:$PERCENT\\s+)?(?:potential\\s+)?(?:upside|downside)\\b(?:\\s+potential\\b)?(?:\\s+of\\s+$PERCENT)?|$PERCENT\\s+(?:rise|fall)\\b|" +
            "(?:bullish|bearish|positive|negative|cautious|upbeat|optimistic)\\b(?:\\s+(?:stance|view)\\b)?",
        'P' to PERCENT,
        'T' to "(?:(?:12[- ]month|one[- ]year|base[- ]case)\\s+)?(?:(?:share |stock )?price target|target price|targets?|fair value|tp)\\b",
        'h' to "(?:stocks? (?:to (?:buy|watch)|picks?|calls?|radar)|key facts|brokerage (?:radar|calls?|views?))\\b",
        'K' to "(?:rating\\s+(?:of\\s+)?['‘\"“]?)?(?:strong\\s+)?(?:$STANCE_WORD|(?<=recommends\\s)buying)\\b(?!-)['’\"”]?(?:\\s+(?:rating|call|tag|stance|recommendation|view)\\b)?",
        'A' to "(?:brokerages?|brokers?|analysts?)\\b",
        'c' to "(?:coverage|covering)\\b",
        'z' to "(?:under review|no longer|withdrawn|suspended|dropped)\\b",
        'Z' to "(?:withdraws?|removes?|suspends?|discontinues|ceases|stops|scraps|pulls|ends|revokes)\\b",
        'G' to "upgrade[sd]?\\b",
        'W' to "downgrade[sd]?\\b",
        'U' to "(?:raise[sd]?|hike[sd]?|lift(?:s|ed)?|ups|increase[sd]?|boost(?:s|ed)?|bump(?:s|ed)?)\\b",
        'D' to "(?:cuts?|lower(?:s|ed)|trim(?:s|med)?|slash(?:es|ed)?|reduce[sd]|pare[sd]?)\\b",
        ' ' to "(?:new|fresh|revised)\\s+(?=(?:price\\s+)?target|rs|₹)",
        'N' to "(?:revise[sd]?|turns?|move[sd]?|shift(?:s|ed)?)\\b",
        'p' to "(?:initiated|rated|seen)\\b",
        'V' to "(?:maintain(?:s|ed)?|retain(?:s|ed)?|keeps?|kept|reiterate[sd]?|reaffirms?|initiates?|starts|has|have|holds|says?|sees?|sets?|gives?|assigns?|recommends?|" +
            "rates?|stays?|remains?|suggests?|pegs?|puts?|implies|implying)\\b",
        'g' to "(?:gets?|receives?|got)\\b",
        'm' to "(?:in focus|rises?|gains?|jumps?|surges?|rall(?:y|ies)|climbs?|soars?|up|down|falls?|slips?|drops?|slides?|declines?|flat|steady|higher|lower|over|nearly)\\b",
        'q' to "(?:results?|earnings|q[1-4](?:\\s?fy[0-9]{2})?|preview)\\b",
        'a' to "(?:as|after|amid|despite|following|citing)\\b",
        'e' to "(?:earlier|previously)\\b",
        'o' to "on\\b",
        'i' to "in\\b",
        'r' to "for\\b",
        't' to "to\\b",
        'f' to "from\\b",
        'y' to "by\\b",
        '&' to "(?:and|while|but|vs)\\b|&",
        ' ' to "(?:an?|the|is|its?|of|at|with|now|still|also|unchanged|today|stock|shares?)\\b",
        ';' to "[;|]|\\s+[-–—]\\s|\\.\\s",
        ',' to ",(?![0-9])",
        ':' to ":",
    ).map { (letter, pattern) -> letter to regex(pattern) }

    private const val SKIPPED = " L"
    private val SEPARATORS = setOf(',', ';', '&')
    private val UNKNOWN = Regex("[A-Za-z0-9][A-Za-z0-9&'’]*")

    /** Capitals that are nobody's name. */
    private val ORDINARY = ("ceo cfo md chairman rbi sebi gst indian us fy eps arpu ebitda nim npa why how what this here " +
        "monday tuesday wednesday thursday friday january february march april june july august september october november december").split(' ').toSet()

    /** What may follow a name and still be the name. */
    private val STOCK_END = regex("(?:\\s+(?:ltd|limited|labs|laboratories|company)\\b)*(?:['’]s?(?![a-z]))?(?:\\s+(?:shares?|stock)\\b(?:\\s+price\\b)?(?!\\s+(?:price\\s+)?target))?")
    private val HOUSE_END = regex(
        "(?:\\s+(?:global|research|securities|institutional equities|equities|capital|broking|financial|services|wealth(?: management)?|group|ltd|limited)\\b)*(?:['’]s?(?![a-z]))?",
    )
    private val SHARES = regex("\\s+(?:shares?|stock)\\b")
    private val HYPHENED = Regex("-[A-Za-z]")

    /** Names the lexicon gives a listed parent, though a figure for them is not one for its share. */
    private val UNLISTED = setOf("reliance retail", "jio platforms", "royal enfield")

    // The shapes, written in those letters.

    private const val WHO = "[AB]A?(?:[,&][AB]A?)*"
    private const val STANCE_TO = "t?K(?:fK)?"
    private const val STANCE_SAID = "(?:[VGWN]*$STANCE_TO|[UD]tK|[VN]*u)"

    /** "To Rs 900", "by 8% to Rs 900", "from Rs 800 to Rs 900", "to Rs 900 from Rs 800". */
    private const val TO = "(?:fR|y?P|yR)?tR(?:fR)?"
    private const val AT = "(?:[V:]?t?R(?:fR)?|Re,?R)"

    /** "Target Rs 900", "Rs 900 target", "target raised to Rs 900". */
    private const val FIGURE = "(?:T$AT|RT|T[UDN]$TO)"
    private const val FIGURE_SAID = "(?:[Vr]*$FIGURE|[UDN]T$TO)"
    private const val GAP = "[,;:&]*"
    private const val BY = "(?:[yf]$WHO|(?:[,;:]?V+|[,;:])?$WHO(?![VGWUDNKTRu:]))"

    /** "On SBI", "in SBI", "for SBI", "to SBI". */
    private const val OF = "[oirt]S"
    private const val SAYS = "(?:$STANCE_SAID$GAP$FIGURE_SAID|$FIGURE_SAID(?:$GAP$STANCE_SAID)?)"
    private const val STOCK_LEADS = "S[mqPaoy]*[,;:a]"

    private val TARGET: List<Regex> = listOf(
        // "SBI: Citi keeps Buy, target Rs 900", "SBI gains 3% as Citi raises target to Rs 900"
        "$STOCK_LEADS$WHO:?$SAYS",
        // "Citi on SBI: maintain Buy, target Rs 900"
        "$WHO$OF$GAP$SAYS",
        // "Citi sets target price of Rs 900 after SBI results"
        "$WHO:?${SAYS}aSq+",
        // "Citi keeps Buy on SBI, target Rs 900"
        "$WHO:?$STANCE_SAID$OF$GAP(?:$STANCE_SAID$GAP)?$FIGURE_SAID",
        // "Citi upgrades SBI to Buy, raises target to Rs 900"
        "$WHO:?[VGWUDN]+S$STANCE_TO$GAP$FIGURE_SAID",
        "${WHO}V+coS$STANCE_TO$GAP$FIGURE_SAID",
        // "Citi: Buy SBI, target Rs 900"
        "$WHO[:V]+KS$GAP$FIGURE_SAID",
        // "Citi raises SBI target to Rs 900", "Citi sets target of Rs 900 on SBI", either with a stance after it
        "$WHO:?(?:V*ST$AT|[UDN]ST$TO|V*T$OF$AT|[UDN]T$OF$TO|$FIGURE_SAID$OF)(?:$GAP$STANCE_SAID(?:$OF)?)?",
        // "SBI target price raised to Rs 900 by Citi", "SBI: Buy, target Rs 900, says Citi"
        "S[,;:]?(?:K$GAP)?$FIGURE$BY?(?:$GAP$STANCE_SAID)?",
        "S[,;:]K$BY$GAP$FIGURE",
        "ST:${WHO}V*R",
        // "SBI share price target at Rs 900: Citi maintains Buy call for SBI"
        "ST$AT:$WHO:?$STANCE_SAID(?:$OF)?",
        // "SBI gets Buy from Citi with target of Rs 900", "SBI upgraded to Buy by Citi, target Rs 900"
        "Sg$FIGURE$BY",
        "S(?:g|[GWp]t?)K(?:fK)?(?:$BY$GAP$FIGURE_SAID|$GAP$FIGURE$BY)",
        // "Buy SBI; target of Rs 900: Citi"
        "KS(?:$GAP$FIGURE$BY?|$BY$GAP$FIGURE)",
    ).map { Regex("(?:h+[,;:]|[^RT]*;)?($it)(?:[,&]?V*u)?(?:;[^S]*O[^S]*|([ao;][^RTzZ]*|,[Vu][^RTzZ]*))?") }

    private const val ONE = "BA?:?(?:$SAYS|$STANCE_SAID|V*R|[UDN]T?$TO)"
    private val ITEM = Regex(ONE)

    /** "SBI target: Citi at Rs 900, Jefferies at Rs 1,000", "Citi neutral on SBI, Jefferies has Buy". */
    private val PAIRS = Regex("(?:h+[,;:])?(?:S[mqPaoy]*T?K?[,;:a]|(?:AV*u$OF[,;:]))?($ONE(?:$OF)?(?:[,;&a]+$ONE(?:$OF)?)+)")

    private const val STANDS = "(?![xXOKoir]|[,&]K)"
    private const val ALONE = "(?![xXO])"
    private const val SAID = "(?:$STANCE_SAID$STANDS|[UDN]T|[GW](?=[,;a]|$))"

    private val STANCE: List<Regex> = listOf(
        "($WHO:?$STANCE_SAID$OF)$ALONE",
        "($WHO:?[VGWUDN]+S$STANCE_TO)$STANDS",
        "(${WHO}V+coS(?:$STANCE_TO)?)$ALONE",
        "($WHO:?(?:(?:[UDN]ST|[UDN]T$OF)(?:y[RP])?(?:$GAP$STANCE_SAID)?|[GW]S(?!t)))$ALONE",
        "($WHO$OF[,:]$SAID)",
        "($WHO[:V]+KS)$ALONE",
        "^[^OX]*?S[^OX]*?(?:[,;a&]|(?<!x):)($WHO:?$SAID)",
        "(?:^|[;:ah])(S[mqPao]*:?(?:(?:g|[GWp]t?)?K(?:fK)?|T[UDN]|[GW]|u[Vp]?)$BY?)$STANDS",
    ).map { Regex(it) }

    /** "Buy SBI", an order that stands alone; its broker may open the headline. */
    private val ORDER = Regex("(?:^|[,;:&hV])(Ko?S$BY?)$ALONE")
    private val OPENS = Regex("^B[:V]")

    private val WITHDRAWN = Regex("BA?(?:Z[^;]*|mS?)[KTc]|z.*[KT]|[KTc].*z")
    private val ACTIVE = Regex("[VGWUDN]")
    private val CALLER = Regex("[AB]")
    private val MOVES_TARGET = Regex("[UDN]")
    private val TARGETS = regex("targets?")
    private val TARGET_MOVES = Regex("[UDN](?=S?T)|(?<=T)[UDN]")
    private val REGRADES = Regex("[UD](?=S?tK)")

    /** Before a figure or a stance that was. */
    private val BEFORE_OLD = setOf('f', 'y')
}
