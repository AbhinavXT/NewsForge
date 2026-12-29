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
    /** Says the view changed or was withdrawn without saying to what figure; no older target outlives it. */
    val unread: Boolean = false,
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
 * Reads broker, stance and target from headlines. A missing figure is better than a wrong one,
 * so anything not plainly said of this stock is left out.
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
            val i = merged.indexOfFirst { repeats(it, call) }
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
        val calls = current.map { carried(it, earlier) }

        val today = day(nowMillis)
        val restated = exDates.filter { it <= today }.maxOrNull()
        val notes = calls.mapNotNull { call ->
            val price = call.target ?: return@mapNotNull null
            val givenAt = call.targetAt ?: return@mapNotNull null
            if (lastPrice == null || price !in lastPrice * LOWEST..lastPrice * HIGHEST) return@mapNotNull null
            if (restated != null && day(givenAt) < restated) return@mapNotNull null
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
        // A target older than a change that gave none is the view that was left behind.
        if (a.unread && b.target != null && b.targetAt!! < a.at) return false
        if (b.unread && a.target != null && a.targetAt!! < b.at) return false
        val sameTarget = a.target != null && a.target == b.target && gap <= SAME_TARGET_MS
        if (a.broker != b.broker) return b.broker == null && sameTarget
        if (a.target != null && b.target != null) return sameTarget
        // Unnamed calls may be anybody's: only the same words of advice join.
        if (a.broker == null && (a.rating == null || a.rating != b.rating)) return false
        return gap <= NO_SECOND_TARGET_MS
    }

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
        )
    }

    /** What one headline says of [symbol]: nothing, one call, or one for each broker plainly paired with a target. */
    private fun read(v: NewsVersion, symbol: String, lexicon: SymbolLexicon): List<BrokerCall> {
        // Longer text overflows the stack of the patterns, and says nothing more.
        val title = withoutOutlet(v.title.take(READ_CHARS), v.source)
        if (YEARS_OUT.containsMatchIn(title)) return emptyList()

        // A house that is this stock, or is spoken of as a share, is the subject and not the broker.
        val all = BrokerHouses.mentions(title)
        val own = all.filter { symbol in BrokerHouses.symbols(it.name) || symbol in lexicon.match(title.substring(it.range)) }
        val brokers = all.filterNot { m -> m in own || spokenOf(title, m.range) || deals(title, m.range) }
        // On a broker's own page a headline is about its shares only when it plainly says so.
        if (own.isNotEmpty()) {
            if (own.any { CALLS_AFTER.containsMatchIn(title.substring(it.range.last + 1)) }) return emptyList()
            if (brokers.isEmpty() && !UNNAMED.containsMatchIn(title) && own.none { spokenOf(title, it.range) }) return emptyList()
        }
        val spans = lexicon.spans(blank(title, brokers.map { it.range }))
        // "Acme arm", "a loan from Acme": the name is there, the story is another's.
        val mine = spans.filter { it.symbol == symbol && !borrowed(title, it) }
        val companies = spans.map { it.symbol }.distinct()
        if (mine.isEmpty() || companies.size >= ROUND_UP) return emptyList()
        val subject = Subject(title, brokers, mine)

        val houses = brokers.map { it.name }.distinct()
        val anyone = houses.isNotEmpty() || UNNAMED.containsMatchIn(title)
        val several = companies.size > 1
        val part = if (several) segment(title, mine.first()) else title.indices
        val withdrawn = WITHDRAWN.containsMatchIn(title)
        val rating = if (withdrawn) null else rating(title, part, brokers, mine, anyone, subject)
        var targets = if (withdrawn) emptySet() else targets(title, brokers, spans, mine, symbol, anyone || rating != null, subject)
        val changed = withdrawn || CHANGED_VIEW.find(title)?.let { subject.holds(it.range.first) } == true

        fun call(broker: String?, rating: Rating?, target: Double?) =
            BrokerCall(broker, rating, target, v.at, listOf(v), unread = changed && target == null)

        if (houses.size > 1) {
            if (!withdrawn && !HIT.containsMatchIn(title) && !SCENARIO.containsMatchIn(title)) paired(title, symbol, lexicon, v)?.let { return it }
            // Two brokers and two figures, not paired above: which is whose is not plain.
            if (FIGURE.findAll(title).mapNotNull { price(it.groupValues[1]) }.distinct().count() > 1) targets = emptySet()
            // Another stock's call may sit beside this one's: keep only the broker in this stock's part.
            if (several) {
                val here = brokers.filter { it.range.first in part }.map { it.name }.distinct()
                val one = here.singleOrNull() ?: return emptyList()
                val target = targets.singleOrNull()
                return if (rating == null && target == null && !changed) emptyList() else listOf(call(one, rating, target))
            }
        }
        val target = targets.singleOrNull()
        val broker = when {
            houses.size > 1 -> SEVERAL
            several && houses.size == 1 && brokers.none { it.range.first in part } && rating == null && target == null -> null
            else -> houses.singleOrNull()
        }
        // "Initiates coverage on Acme" is about Acme, whoever else is named.
        val elsewhere = COVERED.find(title)?.let { c -> mine.none { it.start == c.groups[1]!!.range.first } && c.groupValues[1].lowercase() !in OBJECT_WORDS } == true
        val leaning = LEANING.find(title)
        val spoken = broker != null && !several && !elsewhere && !IPO.containsMatchIn(title) &&
            (changed || (leaning != null && subject.holds(leaning.range.first)))
        val advised = rating != null && !IPO.containsMatchIn(title)
        return if (target != null || advised || spoken) listOf(call(broker, rating, target)) else emptyList()
    }

    private fun spokenOf(title: String, name: IntRange) =
        SUBJECT_AFTER.containsMatchIn(title.substring(name.last + 1)) || SUBJECT_BEFORE.containsMatchIn(title.substring(0, name.first))

    /** A broker that trades, lends, manages an issue or holds shares is not giving a call. */
    private fun deals(title: String, name: IntRange) =
        DEALS_AFTER.containsMatchIn(title.substring(name.last + 1)) || DEALS_BEFORE.containsMatchIn(title.substring(0, name.first))

    private fun borrowed(title: String, name: SymbolSpan): Boolean {
        val before = title.substring(0, name.start)
        val after = title.substring(name.end)
        return BORROWED_AFTER.containsMatchIn(after) || BORROWED_BEFORE.containsMatchIn(before) ||
            (PREPOSITION.containsMatchIn(before) && DEALING.containsMatchIn(after))
    }

    /**
     * Whether what stands at a place in the headline is said of this stock: its name is in that clause, or
     * it is the first name in the headline and the clause names nobody else.
     */
    private class Subject(private val title: String, brokers: List<BrokerHouses.Mention>, private val mine: List<SymbolSpan>) {

        private val plain = blank(title, brokers.map { it.range })
        private val breaks = CLAUSE_BREAK.findAll(title).map { it.range }.toList()
        private val first = strangers(plain.substring(0, mine.first().start)).none()

        fun holds(at: Int): Boolean {
            val from = breaks.lastOrNull { it.last < at }?.let { it.last + 1 } ?: 0
            val to = breaks.firstOrNull { it.first > at }?.first ?: title.length
            if (mine.any { it.start >= from && it.end <= to }) return true
            return first && strangers(blank(plain, mine.map { it.start until it.end }).substring(from, to)).none()
        }

        /** Capitalised words that may be a name. */
        private fun strangers(text: String) = CAPITAL.findAll(text).filterNot { it.value.lowercase().removeSuffix("'s").removeSuffix("’s") in ORDINARY }
    }

    /** "Citi at ₹900, Jefferies at ₹1,000": each part names one broker and one figure, or nothing is paired. */
    private fun paired(title: String, symbol: String, lexicon: SymbolLexicon, v: NewsVersion): List<BrokerCall>? {
        if (!TARGET_WORD.containsMatchIn(title) || lexicon.match(blank(title, BrokerHouses.mentions(title).map { it.range })) != listOf(symbol)) return null
        val parts = PAIR_BREAK.split(title).filter { BrokerHouses.ANY.containsMatchIn(it) }
        val calls = parts.map { part ->
            val brokers = BrokerHouses.mentions(part)
            val house = brokers.map { it.name }.distinct().singleOrNull() ?: return null
            val spans = lexicon.spans(blank(part, brokers.map { it.range }))
            val bare = PAIRED.find(blank(part, brokers.map { it.range } + spans.map { it.start until it.end }))?.let { price(it.groupValues[1]) }
            val mine = spans.filter { it.symbol == symbol }
            val given = if (mine.isEmpty()) null else targets(part, brokers, spans, mine, symbol, true, null).singleOrNull()
            val price = given ?: bare ?: return null
            val rating = if (mine.isEmpty()) null else rating(part, part.indices, brokers, mine, true, null)
            BrokerCall(house, rating, price, v.at, listOf(v))
        }
        return calls.takeIf { it.size > 1 && it.map { c -> c.broker }.distinct().size == it.size }
    }

    /** The stretch of a headline, between its breaks, that holds [name]. */
    private fun segment(title: String, name: SymbolSpan): IntRange {
        val breaks = SEGMENT_BREAK.findAll(title).map { it.range }.toList()
        val from = breaks.lastOrNull { it.last < name.start }?.let { it.last + 1 } ?: 0
        val to = breaks.firstOrNull { it.first >= name.end }?.first ?: title.length
        return from until to
    }

    private fun rating(title: String, part: IntRange, brokers: List<BrokerHouses.Mention>, mine: List<SymbolSpan>, anyone: Boolean, subject: Subject?): Rating? {
        if (ASKED.containsMatchIn(title)) return null
        val found = HashSet<Rating>()
        val plain = blank(title, mine.map { it.start until it.end })
        for (m in RATING.findAll(title)) {
            if (m.range.first !in part || subject?.holds(m.range.first) == false) continue
            val word = m.value.lowercase()
            val before = plain.substring(0, m.range.first)
            val after = title.substring(m.range.last + 1)
            if (OLD_BEFORE.containsMatchIn(before)) continue
            // "Buy on Acme" is Acme's rating, not this stock's.
            val named = OBJECT.find(after)
            if (named != null) {
                val start = m.range.last + 1 + named.groups[1]!!.range.first
                if (mine.none { it.start == start } && named.groupValues[1].lowercase() !in OBJECT_WORDS) continue
            }
            val strong = word !in WEAK
            // "Says buy Acme" is Acme's too.
            val next = NEXT_CAPITAL.find(after)
            val nextStart = next?.let { m.range.last + 1 + it.groups[1]!!.range.first }
            val meant = mine.any { it.start == nextStart }
            if (!strong && next != null && !meant && next.groupValues[1].lowercase() !in AFTER_RATING) continue
            val stated = strong || AFTER_VERB.containsMatchIn(before) || AS_RATING.containsMatchIn(after) ||
                brokers.any { it.range.last < m.range.first && title.substring(it.range.last + 1, m.range.first).isBlank() } ||
                (OPENS.containsMatchIn(title.substring(0, m.range.first)) && (meant || CLOSES.containsMatchIn(after)))
            if (!stated || NOT_A_RATING.containsMatchIn(after) || (TO_BEFORE.containsMatchIn(before) && !CHANGED.containsMatchIn(before))) continue
            if (!anyone && !(word.endsWith("weight") && named != null) && !TARGET_WORD.containsMatchIn(title)) continue
            found += when (word) {
                "buy", "add", "accumulate", "outperform", "overweight" -> Rating.BUY
                "sell", "reduce", "underperform", "underweight" -> Rating.SELL
                else -> Rating.HOLD
            }
        }
        return found.singleOrNull()
    }

    /** Every different figure the headline plainly calls this stock's target. */
    private fun targets(
        title: String,
        brokers: List<BrokerHouses.Mention>,
        spans: List<SymbolSpan>,
        mine: List<SymbolSpan>,
        symbol: String,
        context: Boolean,
        subject: Subject?,
    ): Set<Double> {
        // A target already reached is done with.
        if (HIT.containsMatchIn(title)) return emptySet()
        val scenarios = SCENARIO.containsMatchIn(title)
        val restated = BEFORE_NOW.containsMatchIn(title) && TARGET_WORD.containsMatchIn(title)
        val others = spans.filter { it.symbol != symbol }
        // "A and B: target" is one figure for two; whose it is cannot be told.
        if (spans.zipWithNext().any { (a, b) -> a.symbol != b.symbol && LIST_GAP.matches(title.substring(a.end, b.start)) }) return emptySet()
        // Names this stock and its brokers are not words that stand between "target" and its figure.
        val plain = blank(title, brokers.map { it.range } + mine.map { it.start until it.end })
        val found = HashSet<Double>()
        for (m in FIGURE.findAll(plain)) {
            val value = price(m.groupValues[1]) ?: continue
            val after = plain.substring(m.range.last + 1)
            var before = plain.substring(0, m.range.first)
            if (NOT_A_PRICE.containsMatchIn(after) || RANGE.containsMatchIn(after) || STOP_AFTER.containsMatchIn(after) || EARLIER_AFTER.containsMatchIn(after)) continue
            if (subject?.holds(m.range.first) == false) continue
            // Of a bull, bear and base case only the base one is the target.
            if (scenarios && !BASE_CASE.containsMatchIn(clause(title, m.range.first))) continue
            val moved = FROM_TO.find(before)
            if (moved != null) {
                // "From 1,100 to 1,200" is a move only with a word for moving; otherwise it is a spread.
                if (!MOVED.containsMatchIn(title)) continue
                before = before.substring(0, moved.range.first)
            }
            BY_TO.find(before)?.let { before = before.substring(0, it.range.first) + " to " }
            if (restated && NOW_BEFORE.containsMatchIn(before)) {
                found += value
                continue
            }
            if (NOT_NOW.containsMatchIn(before)) continue

            val leading = LEADING.find(before)
            val trailing = TRAILING.find(after)
            val phrase: MatchResult
            val at: Int
            if (leading != null && gapIsClean(leading.groupValues[2])) {
                phrase = leading
                at = leading.range.first
            } else if (trailing != null) {
                phrase = trailing
                at = m.range.first
            } else {
                continue
            }
            val words = phrase.groupValues[1].lowercase()
            if (!context && words != "price target" && words != "target price") continue
            // "Acme target": a name before the word that is not this stock's is another company's.
            val last = LAST_WORD.find(before.substring(0, minOf(at, before.length)))?.groupValues?.get(1)
            if (last != null && (last.lowercase().split('-').any { it in BUSINESS } || (last[0].isUpperCase() && last.lowercase() !in BEFORE_TARGET))) continue
            // Names are blanked in [plain], so whose it is said to be is read from the headline itself.
            val rest = title.substring(if (phrase === trailing) m.range.last + 1 + trailing!!.range.last + 1 else m.range.last + 1)
            val whose = OBJECT.find(rest)
            if (whose != null) {
                val start = title.length - rest.length + whose.groups[1]!!.range.first
                if (mine.none { it.start == start } && whose.groupValues[1].lowercase() !in OBJECT_WORDS) continue
            }
            if (others.isNotEmpty() && !standsWith(title, mine, others, m.range)) continue
            found += value
        }
        return found
    }

    /** With other stocks in the headline, the figure must follow this one's name, or be said to be for it. */
    private fun standsWith(title: String, mine: List<SymbolSpan>, others: List<SymbolSpan>, figure: IntRange): Boolean {
        val name = mine.lastOrNull { it.end <= figure.first }
        if (name != null) {
            val between = title.substring(name.end, figure.first)
            return others.none { it.start >= name.end && it.start < figure.first } && !HARD_BREAK.containsMatchIn(between)
        }
        val next = mine.firstOrNull { it.start > figure.last } ?: return false
        return FOR_NEXT.matches(title.substring(figure.last + 1, next.start))
    }

    private fun clause(title: String, at: Int): String {
        val breaks = CLAUSE_BREAK.findAll(title).map { it.range }.toList()
        val from = breaks.lastOrNull { it.last < at }?.let { it.last + 1 } ?: 0
        return title.substring(from, breaks.firstOrNull { it.first > at }?.first ?: title.length)
    }

    private fun gapIsClean(gap: String): Boolean = GAP_WORD.findAll(gap).all { it.value.lowercase() in IN_GAP }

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

    private fun words(list: String) = list.split(' ').toSet()

    private val OUTLET = Regex("\\s[-|–—]\\s([^-|–—]+)$")
    private val YEARS_OUT = regex("(?:targets?|prediction|forecast)\\s+(?:(?:for|by|in|to)\\s+)?20[2-9][0-9]\\b(?!\\.)")
    private val SUBJECT_AFTER = regex(
        "^(?:\\s+(?:financial(?: services)?|wealth(?: management)?|ltd|limited))*(?:['’]s?)?\\s+" +
            "(?:shares?|share price|stock(?!\\s+picks?)|q[1-4]|results|net profit|profit|revenue|ipo|board|dividend|mutual fund|amc)\\b",
    )
    private val SUBJECT_BEFORE = regex("\\b(?:buy|sell|hold|accumulate|(?:rating|coverage|target|bullish|bearish) on)\\s+$")
    private val UNNAMED = regex("\\b(?:brokerages?|brokers?|analysts?)\\b")
    private val LEANING = regex("\\b(?:upside|downside|bullish|bearish|coverage|rating|stance)\\b")
    private val IPO = regex("\\bipos?\\b")
    private val TARGET_WORD = regex("\\b(?:targets?|fair value)\\b")

    private val RATING = regex("\\b(?:buy|add|accumulate|outperform|overweight|hold|neutral|equal[- ]?weight|sell|reduce|underperform|underweight)\\b(?!-)")
    private val WEAK = words("buy add hold sell reduce neutral")
    private val ASKED = regex("\\bbuy,?\\s*(?:sell|hold)\\b|\\bshould\\b|\\b(?:buy|sell|hold)\\b[^;|]*\\?|\\bstocks? to (?:buy|sell)\\b")
    private val OLD_BEFORE = regex("\\bfrom\\s+['‘\"]?$")
    private val TO_BEFORE = regex("\\bto\\s+['‘\"]?$")
    private val CHANGED = regex("\\b(?:upgrad|downgrad|rating|cuts?\\b|moves?\\b|moved|raises?\\b|raised|lowers?\\b|lowered|shifts?)\\w*[^;|]{0,40}$")
    private val AFTER_VERB = regex(
        "\\b(?:maintain|retain|keep|reiterat|initiat|upgrad|downgrad|rates?|rated|recommend|assign|says?|suggest|stays?|cuts?|moves?|moved|raises?|raised|lowers?|lowered|shifts?)\\w*" +
            "(?:\\s+(?:it|the stock|with|to|at|a|an))*\\s+['‘\"]?$",
    )
    private val AS_RATING = regex("^['’\"]?\\s+(?:rating|call|tag|stance|recommendation|on)\\b")
    private val OPENS = regex("(?:^|[:;,|(–—]|\\s-)\\s*['‘\"]?$")
    private val CLOSES = regex("^['’\"]?\\s*(?:$|[,;:|)]|target\\b|with\\b)")
    private val NOT_A_RATING = regex("^\\s*(?:stake|back\\b|more shares|shares worth)")
    private val NEXT_CAPITAL = Regex("^['’\"]?\\s+([A-Z][A-Za-z&'’]*)")
    private val AFTER_RATING = words("rating call tag stance recommendation target price on for with says after as despite amid at")
    /** What a rating or a target is said to be on. */
    private val OBJECT = Regex("^(?:\\s+(?i:rating|call))?\\s+(?i:on|for)\\s+([A-Z][A-Za-z&'’]*)")
    private val COVERED = Regex("\\b(?i:coverage (?:on|of))\\s+([A-Z][A-Za-z&'’]*)")
    private val OBJECT_WORDS = words("it its this that the stock fy strong robust better growth december january february march april may june july august september october november")

    private val FIGURE = regex("(?:\\brs\\.?|\\binr\\b|₹)\\s*([0-9]+(?:,[0-9]+)*(?:\\.[0-9]+)?)")
    private val NOT_A_PRICE = regex(
        "^\\s*(?:-\\s*)?(?:crores?|cr\\b|lakh|trillion|billion|bn\\b|million|mn\\b|/\\s*t\\b|a tonne|dividend|profit|revenue|sales|ebitda|eps\\b|earnings|" +
            "per[ -](?:tonne|ton|barrel|kg|unit|share (?:dividend|earnings|profit)))",
    )
    private val RANGE = regex(
        "^\\s*(?:(?:-|–)\\s*(?:rs\\.?|₹)?|to\\s+(?:rs\\.?|₹)?|(?:and|or|,)\\s*(?:rs\\.?|₹))\\s*(?:[0-9]+(?:,[0-9]+)+|[0-9]{2,})(?![0-9%]|\\.[0-9]*%|\\s*(?:%|months?|crore|cr\\b))",
    )
    /** A stop-loss named after its figure, not the label of the one that follows. */
    private val STOP_AFTER = regex("^\\s*stop(?:[- ]?loss)?\\b(?![^;|₹0-9]{0,10}(?:rs|₹))")
    private val EARLIER_AFTER = regex("^\\s*(?:earlier|previously|previous|before|old)\\b")
    private val BEFORE_NOW = regex("[0-9]\\s+(?:earlier|previously|before)\\b")
    private val NOW_BEFORE = regex("\\bnow\\s+(?:at\\s+)?$")
    private val FROM_TO = regex("\\bfrom\\s+(?:rs\\.?|inr|₹)\\s*[0-9]+(?:,[0-9]+)*(?:\\.[0-9]+)?\\s+to\\s+$")
    private val BY_TO = regex("\\bby\\s+(?:(?:rs\\.?|inr|₹)\\s*[0-9]+(?:,[0-9]+)*|[0-9.]+\\s*%)\\s+to\\s+$")
    private val MOVED = regex("\\b(?:rais|hik|cut|lower|revis|increas|upgrad|downgrad|lift|trim|slash|boost|mov|bump|reduc|up)\\w*")
    private val NOT_NOW = regex(
        "(?:\\b(?:from|by|was|vs\\.?|versus|against|than)|\\b(?:old|previous|earlier|prior)\\b[^₹;]{0,30}|(?:stop[- ]?loss|\\bsl\\b)[^₹0-9]{0,15})\\s*$",
    )
    private val HIT = regex(
        "\\b(?:hits|met|meets|achiev\\w+|reach\\w+|cross\\w+|tops|topped|surpass\\w+|breach\\w+|exceed\\w+|past|above)(?:\\s+[\\w'’.]+){0,3}?\\s+targets?\\b|" +
            "\\btargets?\\b(?:[^;|,]|,(?=[0-9])){0,20}?\\b(?:hit|met|achieved|reached|crossed|surpassed|breached)\\b",
    )
    private val SCENARIO = regex("\\b(?:bull|bear|blue[- ]sky|best|worst|upside|downside)[- ](?:case|scenario)\\b")
    private val BASE_CASE = regex("\\bbase[- ]case\\b")

    private const val TAKEN = "(?:buy|sell|hold|add|reduce|outperform|overweight|underweight|underperform|neutral|accumulate|rating|coverage|call|target|view|stance)"
    private val WITHDRAWN = regex(
        "\\b(?:no longer|not|never|without|remov\\w+|withdr\\w+|drop(?:s|ped|ping)?|scrap\\w*|suspend\\w*|discontinu\\w+|revok\\w+|ceas\\w+|stops?|loses?|lost|ends)\\b" +
            "[^;|,%0-9]{0,30}?\\b$TAKEN\\b|\\b(?:rating|coverage|target|call)\\b[^;|,]{0,20}?\\b(?:suspended|withdrawn|removed|dropped|scrapped|under review)\\b",
    )
    private val CHANGED_VIEW = regex(
        "\\b(?:downgrad\\w*|upgrad\\w*|under review|turns? (?:bearish|bullish|cautious|negative|positive|neutral))\\b|" +
            "\\b(?:cuts?|lowers?|raises?|hikes?|lifts?|trims?|slashes|boosts?|revises?|moves?|shifts?)\\b[^;|]{0,30}?\\b(?:target|rating|stance|" +
            "to (?:a )?(?:buy|sell|hold|neutral|reduce|add|outperform|underperform|overweight|underweight|equal[- ]?weight))\\b|" +
            "\\btarget\\b[^;|]{0,20}?\\b(?:cut|lowered|raised|hiked|revised|trimmed|slashed)\\b",
    )

    private val CALLS_AFTER = regex("^(?:['’]s)?\\s+(?:says?|sees?|sets?|maintains?|retains?|keeps?|initiates?|picks?|upgrades?|downgrades?|recommends?|reiterates?|raises?|cuts?|rates?|is bullish|is bearish)\\b(?!\\s+(?:dividend|stake))")
    private val DEALS_AFTER = regex(
        "^(?:['’]s)?\\s+(?:(?:to|also|has|now|will|may)\\s+){0,2}(?:buys|sells|bought|sold|acquir\\w+|lends?|lent|loans?|manag(?:e|es|ed|ing)|arrang\\w+|underwr\\w+|" +
            "offload\\w*|invest\\w*|picks? up|pares?|exits?|snaps? up|(?:raises?|cuts?|trims?) (?:stake|exposure)|exposure|stake|holding|funds?|" +
            "holds?(?!\\s+(?:on to\\s+)?(?:its\\s+)?(?:buy|sell|neutral|rating|target|stance|view|overweight|underweight|outperform)))\\b|" +
            "^[^;|]{0,20}\\b(?:among|as) (?:the )?(?:lenders|bankers|lead)",
    )
    private val DEALS_BEFORE = regex("\\b(?:loans?|stake|shares?|debt|funds?|mandate|deal)\\b[^;|,]{0,20}\\b(?:from|by|to|with)\\s+$|\\bcuts\\s+(?=exposure)")

    private val BORROWED_AFTER = regex("^(?:['’]s)?(?:\\s+|-)(?:arm|unit|subsidiary|loans?|backed|led|funded|owned|promoted|investee|funding|mf|amc|mutual|ventures|securities|capital|general|life)\\b")
    private val BORROWED_BEFORE = regex("\\b(?:orders?|loans?|contracts?|deals?|funding|investment)\\s+(?:from|by|with)\\s+$")
    private val PREPOSITION = regex("\\b(?:on|from|by|with|after)\\s+$")
    private val DEALING = regex("^(?:['’]s)?\\s+(?:order|deal|contract|stake|debt|investment)s?\\b")

    private val CLAUSE_BREAK = regex("[;|]|,\\s|\\s[-–—]\\s|\\s(?:as|while|after|amid|but|and)\\s")
    private val CAPITAL = Regex("(?<![A-Za-z0-9₹])[A-Z][A-Za-z'’]+")

    private const val PHRASE = "(price target|target price|fair value|targets?|tp)"
    private val LEADING = regex("\\b$PHRASE\\b([^₹;|]{0,40}?)$")
    private val TRAILING = regex("^\\s*(?:(?:12[- ]month|share price|price)\\s+)?$PHRASE\\b(?!\\s+(?:of|at|to)\\s+(?:rs|₹))")
    private val GAP_WORD = regex("[a-z0-9&]+")
    private val IN_GAP = words(
        "on for of to at the its a is as s raised raises hiked hikes cut cuts lowered lowers revised revises increased increases " +
            "set sets new by now price stock share shares per unchanged",
    )
    private val LAST_WORD = regex("([a-z][a-z'’-]*)(?:['’]s)?[\\s:,'‘\"(-]*$")
    private val BEFORE_TARGET = words(
        "price share stock stock's new fresh revised raise raises raised hike hikes hiked lift lifts lifted cut cuts lower lowers lowered " +
            "set sets keep keeps maintain maintains retain retains see sees give gives given with a an the its of and on month year bullish " +
            "bearish higher street analyst analysts brokerage buy sell hold add reduce neutral outperform underperform overweight underweight " +
            "accumulate rating call reiterates ups trims slashes boosts increases revises has",
    )
    private val BUSINESS = words("dividend ebitda eps tonne earnings margin per sales revenue export exports disinvestment collection collections profit growth aum business booking bookings inflow inflows order capex deposit loan credit production capacity fundraise fundraising")

    private val ORDINARY = BEFORE_TARGET + IN_GAP + OBJECT_WORDS + words(
        "key facts brokerage brokerages brokers broker analyst analysts call calls today target targets price rs inr buy sell hold why how what " +
            "q fy tp stock stocks shares upgrade upgrades downgrade downgrades rating ratings sees says after as with upside downside " +
            "citi tips trade monday tuesday wednesday thursday friday also now here check top pick implies base bull bear case nd rd th",
    )

    private val SEGMENT_BREAK = regex("[;|]|,(?![0-9])|\\s(?:and|while|but|plus)\\s")
    private val PAIR_BREAK = regex("[;|]|,(?![0-9])|\\s(?:and|while|but|vs)\\s")
    private val PAIRED = regex("^\\W*(?:\\s*(?:at|says|sees|has|with))*\\s*(?:rs\\.?|₹)\\s*([0-9]+(?:,[0-9]+)*(?:\\.[0-9]+)?)\\s*$")
    private val HARD_BREAK = regex("[;|]")
    private val LIST_GAP = regex("\\s*(?:,|&|and|,\\s*and)\\s*")
    private val FOR_NEXT = regex("\\s*(?:price )?(?:target\\s*)?(?:price )?(?:on|for)\\s+")
}
