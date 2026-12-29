package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.dedupe.Similarity
import com.abhinavxt.newsforge.core.dedupe.UrlCanonicalizer
import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.quote.EarningsHistory
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import java.util.IdentityHashMap
import java.util.Locale
import kotlin.math.abs

/** One article, stored or from the web. */
data class NewsVersion(
    val id: String,
    /** Null: from the web, not stored. */
    val clusterId: String?,
    val title: String,
    val detail: String?,
    val source: String,
    val link: String,
    val at: Long?,
    val category: Category,
    val tier: SourceTier,
    val feedKind: FeedKind,
    val named: List<String>,
    val tags: List<String>,
    val read: Boolean,
    val saved: Boolean,
)

/** The stories about one event; [versions] has filings first, then reports, earliest first. */
data class NewsEvent(
    val versions: List<NewsVersion>,
    val headline: NewsVersion,
    val kind: Category,
    /** Zero when no version is dated, as is [latestAt]. */
    val firstAt: Long,
    val latestAt: Long,
    val sites: Int,
    val filings: Int,
    val minor: Boolean,
) {
    val key: String get() = headline.id
}

/** A reason two stories cannot be about one event. */
internal enum class Against {
    ALONE, STANCE, COMPANY, ROUND_UP, PERIOD, DAY, DIRECTION, PERCENT, AMOUNT, CUSTOMER, NUMBER, OUTLOOK, UNIT,
    ITEM, PLACE, AUTHORITY, STAGE, POST, DEAL, PAYOUT,

    /** Figures of different things, or how far the share price moved. */
    FIGURE,

    /** Each has a word the other lacks that could name another event. */
    TELLING;

    /** Only a difference in how it is told, which agreement on the facts outweighs. */
    val wording: Boolean get() = this == FIGURE || this == TELLING
}

/** A reason to think they are, best first. */
internal enum class Evidence {
    SAME,

    /** The same kind of happening, and at least two facts of it. */
    FACTS, WORDS, RESULTS,

    /** The one cyber attack, or fire in a town, that a company has in three days. */
    INCIDENT,

    /** One person's change of post, or one holder's. */
    POST,

    /** One deal with one counterparty, at the same stage. */
    DEAL,

    /** One dividend, by its amount or its record date. */
    PAYOUT,

    /** Two moves of the share price put down to the same thing. */
    CAUSE,

    /** The same percentage and three telling words, such as one limit in one bill. */
    PERCENT_WORDS, KIND_AMOUNT, AMOUNT_WORDS, KIND_ITEM
}

/**
 * Groups stories about one event for display. A wrong merge is worse than a missed one, so a story joins
 * only with [Evidence] that it tells of the group's first story, and with nothing [Against] any story in it.
 * Agreement on the facts outweighs different wording; it never outweighs a different fact.
 */
object NewsGroups {

    /** Western Railway is not South Western Railway. */
    private val COMPASS = setOf("north", "south", "east", "west", "northern", "southern", "eastern", "western", "central")

    private const val COPY_MS = 24L * 60 * 60 * 1000
    private const val WINDOW_MS = 72L * 60 * 60 * 1000
    private const val RESULTS_WINDOW_MS = EarningsHistory.SAME_EVENT_DAYS * 24L * 60 * 60 * 1000

    /** [facts]: they agree on enough for different wording not to matter. */
    private class Fit(val evidence: Evidence, val facts: Boolean)

    private class Item(val v: NewsVersion, val facts: Facts, val minor: Boolean)

    /** @return the events, the one with the latest story first. */
    fun of(
        versions: List<NewsVersion>,
        symbol: String,
        isMinor: (NewsVersion) -> Boolean = { false },
        lexicon: SymbolLexicon = SeedSymbols.LEXICON,
    ): List<NewsEvent> {
        // Reading a story is most of the work, so each is read once.
        val read = IdentityHashMap<NewsVersion, Facts>()
        val facts = { v: NewsVersion -> read.getOrPut(v) { EventFacts.of(v, symbol, lexicon) } }
        val items = withoutCopies(versions, facts)
            .sortedWith(compareBy<NewsVersion, Long?>(nullsLast()) { it.at }.thenBy { it.link }.thenBy { it.id })
            .map { Item(it, facts(it), isMinor(it)) }
        val groups = ArrayList<MutableList<Item>>()
        for (item in items) {
            val fits = if (item.facts.alone) {
                emptyList()
            } else {
                groups.mapNotNull { group -> fit(item, group)?.let { group to it } }
            }
            // Fitting two events that cannot be one means it is not clear which it reports.
            val unclear = fits.indices.any { i ->
                (i + 1 until fits.size).any { j ->
                    clash(fits[i].first, fits[j].first, wordingAside = fits[i].second.facts && fits[j].second.facts)
                }
            }
            // minByOrNull keeps the earlier group on a tie.
            val best = if (unclear) null else fits.minByOrNull { it.second.evidence }?.first
            if (best != null) best.add(item) else groups.add(mutableListOf(item))
        }
        return groups.map(::event).sortedWith(compareByDescending<NewsEvent> { it.latestAt }.thenBy { it.key })
    }

    private fun fit(item: Item, group: List<Item>): Fit? {
        val first = group.first()
        val at = item.v.at
        val start = first.v.at
        val dated = at != null && start != null
        if (dated) {
            val window = if (item.facts.report && first.facts.report) RESULTS_WINDOW_MS else WINDOW_MS
            if (at!! - start!! > window) return null
        }
        // Evidence is asked of the first story alone, so that no chain leads from one event to the next.
        val found = evidence(item.v, item.facts, first.v, first.facts) ?: return null
        // Without a date nothing but the same words places a story.
        if (!dated && item.facts.headline != first.facts.headline) return null
        val facts = agree(item.facts, first.facts) != null
        return Fit(found, facts).takeUnless { group.any { differ(item.facts, it.facts, facts) } }
    }

    private fun differ(a: Facts, b: Facts, wordingAside: Boolean) = against(a, b).any { !(wordingAside && it.wording) }

    private fun clash(a: List<Item>, b: List<Item>, wordingAside: Boolean): Boolean =
        a.any { x -> b.any { y -> differ(x.facts, y.facts, wordingAside) } }

    internal fun against(a: Facts, b: Facts): Set<Against> {
        val found = LinkedHashSet<Against>(0)
        if (a.alone || b.alone) found += Against.ALONE
        if (a.stance != b.stance) found += Against.STANCE
        val ours = a.named.toSet()
        val theirs = b.named.toSet()
        // Nothing in common, another company named first, or each naming one the other does not.
        if (ours.none { it in theirs } || (a.named.first() != b.named.first() && ours != theirs) ||
            (!ours.containsAll(theirs) && !theirs.containsAll(ours))
        ) {
            found += Against.COMPANY
        }
        // A round-up joins only its own copies, never the story of one company in it.
        val roundUp = ours.size >= 4 || theirs.size >= 4 || a.others != b.others || (found.isEmpty() && ours != theirs && (a.listed || b.listed))
        if (roundUp && a.title != b.title) found += Against.ROUND_UP
        val p = a.period
        val q = b.period
        if (p != null && q != null && (p.quarter != q.quarter || (p.fy != null && q.fy != null && p.fy != q.fy))) {
            found += Against.PERIOD
        }
        if (disjoint(a.days, b.days)) found += Against.DAY
        val results = a.report && b.report
        // One report may lead with profit and another with sales, so their figures need not agree.
        val otherMeasures = results && disjoint(a.measures, b.measures)
        if (moved(a, b)) found += Against.DIRECTION
        if (!otherMeasures && disjoint(a.percents, b.percents)) found += Against.PERCENT
        if (!otherMeasures && a.lead.any { (currency, money) -> b.lead[currency]?.let { !overlaps(money, it) } == true }) {
            found += Against.AMOUNT
        }
        if (a.customer != null && b.customer != null && !same(a.customer, b.customer)) found += Against.CUSTOMER
        if (disjoint(a.moves, b.moves)) found += Against.FIGURE
        if (disjoint(a.numbers, b.numbers)) found += if (countOtherThings(a, b)) Against.FIGURE else Against.NUMBER
        if (!within(a.item, b.item)) found += Against.ITEM
        if (a.changes.isNotEmpty() && b.changes.isNotEmpty() && a.changes.none { x -> b.changes.any { x.fits(it) } }) found += Against.POST
        if (a.deal != null && b.deal != null && a.deal.differs(b.deal)) found += Against.DEAL
        if (a.payout != null && b.payout != null && (disjoint(a.payout.of, b.payout.of) || disjoint(a.payout.type, b.payout.type))) {
            found += Against.PAYOUT
        }
        if (disjoint(a.places, b.places)) found += Against.PLACE
        if (disjoint(a.authorities, b.authorities)) found += Against.AUTHORITY
        if (a.happening == b.happening && a.stage != b.stage) found += Against.STAGE
        if ((a.report || b.report) && a.forward != b.forward) found += Against.OUTLOOK
        if (results && !a.filing && !b.filing && a.units != b.units) found += Against.UNIT
        // Results are worded every which way, and are matched by company and quarter instead.
        // One customer written two ways is not a difference.
        val customer = if (a.customer != null && b.customer != null && same(a.customer, b.customer)) {
            a.customer.words + a.customer.initials + b.customer.words + b.customer.initials
        } else {
            emptySet()
        }
        val left = a.telling - customer
        val right = b.telling - customer
        if (!results && !within(left, right)) found += Against.TELLING
        return found
    }

    private fun countOtherThings(a: Facts, b: Facts) =
        a.counts.size >= a.numbers.size && b.counts.size >= b.numbers.size && a.counts.none { x -> b.counts.any { y -> x.of.any { it in y.of } } }

    private fun moved(a: Facts, b: Facts) = a.direction.isNotEmpty() && b.direction.isNotEmpty() && a.direction != b.direction

    internal fun evidence(x: NewsVersion, a: Facts, y: NewsVersion, b: Facts): Evidence? {
        val sameWords = a.headline.isNotEmpty() && a.headline == b.headline
        val shared = a.words.count { it in b.words }
        val amount = sameAmount(a, b)
        // Two filings share a form name and boilerplate whatever they report, so words alone say little.
        val filings = a.filing && b.filing
        return when {
            sameWords || (x.clusterId != null && x.clusterId == y.clusterId) -> Evidence.SAME
            agree(a, b) == Evidence.FACTS -> Evidence.FACTS
            !filings && a.words.size >= 4 && b.words.size >= 4 &&
                Similarity.containment(a.words, b.words) >= 0.60 && Similarity.jaccard(a.words, b.words) >= 0.40 -> Evidence.WORDS
            a.report && b.report && a.outcome && b.outcome && !a.forward && !b.forward -> Evidence.RESULTS
            agree(a, b) != null -> agree(a, b)
            amount && (sameKind(x, a, y, b) || sameHappening(a, b)) -> Evidence.KIND_AMOUNT
            amount && shared >= 3 -> Evidence.AMOUNT_WORDS
            !filings && sameHappening(a, b) && a.item.isNotEmpty() && a.item == b.item -> Evidence.KIND_ITEM
            else -> null
        }
    }

    private fun sameHappening(a: Facts, b: Facts) = a.happening != null && a.happening == b.happening

    /** Agreement strong enough to outweigh different wording. Results are matched by company and quarter instead. */
    private fun agree(a: Facts, b: Facts): Evidence? = when {
        (a.filing && b.filing) || (a.report && b.report) -> null
        sameHappening(a, b) && agreements(a, b) >= 2 -> Evidence.FACTS
        sameHappening(a, b) && incident(a, b) -> Evidence.INCIDENT
        a.changes.any { x -> b.changes.any { x.matches(it) } } -> Evidence.POST
        a.deal != null && b.deal != null && a.deal.matches(b.deal) -> Evidence.DEAL
        a.payout != null && b.payout != null && (sameAmount(a, b) || a.days.any { it in b.days }) -> Evidence.PAYOUT
        a.cause.size >= 2 && b.cause.size >= 2 && within(a.cause, b.cause) -> Evidence.CAUSE
        a.percents.any { it in b.percents } && a.telling.count { it in b.telling }.let { it >= 3 && it * 2 >= minOf(a.telling.size, b.telling.size) } -> Evidence.PERCENT_WORDS
        else -> null
    }

    private fun sameAmount(a: Facts, b: Facts) =
        a.lead.any { (currency, money) -> b.lead[currency]?.let { close(money.low, it.low) && close(money.high, it.high) } == true }

    /** The facts on which two stories of one kind agree; none unless one is a figure. */
    private fun agreements(a: Facts, b: Facts): Int {
        val counts = a.counts.filter { x -> b.counts.any { y -> x.number == y.number && x.of.any { it in y.of } } }
        var figures = 0
        if (sameAmount(a, b)) figures++
        // Both ends of "4-6%" say more than one figure would.
        figures += a.percents.count { it in b.percents }.coerceAtMost(2)
        // "700 buses" says how many and of what.
        if (counts.isNotEmpty()) figures += if (counts.any { !it.measure && it.number.length >= 2 }) 2 else 1
        if (figures == 0) return 0
        var others = 0
        if (mentions(a.customer, b) || mentions(b.customer, a)) others++
        if (a.period != null && a.period == b.period) others++
        if (a.named.toSet().intersect(b.named.toSet()).size >= 2) others++
        if (a.places.any { it in b.places }) others++
        if (a.authorities.any { it in b.authorities }) others++
        if (a.item.any { it in b.item } || a.telling.any { it in b.telling && !a.happening!!.says(it) }) others++
        return figures + others
    }

    /** [customer] is the other story's too, wherever in the headline it stands. */
    private fun mentions(customer: Customer?, b: Facts) = customer != null &&
        (b.customer?.let { same(customer, it) } == true || b.words.containsAll(customer.words) || customer.initials.any { it in b.words })

    /** Two incidents of one kind at one company within the window are one, unless told as another or a later step. */
    private fun incident(a: Facts, b: Facts): Boolean {
        if (!a.saysWho || !b.saysWho || a.named.toSet() != b.named.toSet() || a.scope != b.scope || a.advice || b.advice || a.authorities != b.authorities) return false
        return when (a.happening) {
            Happening.CYBER -> true
            Happening.OUTAGE, Happening.ACCIDENT, Happening.THEFT -> a.places.any { it in b.places }
            else -> false
        }
    }

    /** A filing's category is guessed from its boilerplate, so the report's alone counts. */
    private fun sameKind(x: NewsVersion, a: Facts, y: NewsVersion, b: Facts): Boolean = when {
        a.filing && !b.filing -> y.category != Category.OTHER
        b.filing && !a.filing -> x.category != Category.OTHER
        else -> x.category == y.category && x.category != Category.OTHER
    }

    private fun <T> disjoint(a: Set<T>, b: Set<T>) = a.isNotEmpty() && b.isNotEmpty() && a.none { it in b }

    private fun close(a: Double, b: Double) = abs(a - b) <= 0.02 * maxOf(a, b)

    private fun overlaps(a: Money, b: Money) = (a.low <= b.high && b.low <= a.high) || close(a.high, b.low) || close(b.high, a.low)

    /** One name within the other, or one written as the other's initials. Sharing a word is not enough: two railways do. */
    private fun same(a: Customer, b: Customer) =
        a.words.intersect(COMPASS) == b.words.intersect(COMPASS) && (a.words.containsAll(b.words) || b.words.containsAll(a.words) ||
            a.initials.any { it in b.words } || b.initials.any { it in a.words })

    /**
     * Drops a web story that is the same article as a stored one: the same link, or the same outlet telling it
     * in the same words within a day. Anything short of that stays, as nothing may be hidden.
     */
    private fun withoutCopies(versions: List<NewsVersion>, facts: (NewsVersion) -> Facts): List<NewsVersion> {
        val stored = versions.filter { it.clusterId != null }
        val links = stored.mapTo(HashSet()) { UrlCanonicalizer.canonicalize(it.link) }
        val told = stored.groupBy { it.source.lowercase(Locale.US) to EventFacts.tokens(it.title).toSet() }
        fun copy(web: NewsVersion): Boolean {
            if (UrlCanonicalizer.canonicalize(web.link) in links) return true
            val words = EventFacts.tokens(web.title).toSet()
            val at = web.at
            if (words.isEmpty() || at == null) return false
            return told[web.source.lowercase(Locale.US) to words].orEmpty().any { kept ->
                kept.at != null && abs(kept.at - at) <= COPY_MS &&
                    facts(web).let { a ->
                        val b = facts(kept)
                        !moved(a, b) && !disjoint(a.percents, b.percents)
                    }
            }
        }
        return versions.filter { it.clusterId != null || !copy(it) }
    }

    private fun event(group: List<Item>): NewsEvent {
        val (filings, reports) = group.partition { it.facts.filing }
        val ordered = filings + reports
        // Stored before web, as only a stored story can be saved; a filing's title is a form name.
        val headline = reports.firstOrNull { it.v.clusterId != null && !it.minor }
            ?: reports.firstOrNull { it.v.clusterId == null && !it.minor }
            ?: reports.firstOrNull { it.v.clusterId == null }
            ?: filings.firstOrNull()
            ?: reports.first()
        val dated = group.mapNotNull { it.v.at }
        return NewsEvent(
            versions = ordered.map { it.v },
            headline = headline.v,
            kind = ordered.firstOrNull { it.v.category != Category.OTHER }?.v?.category ?: Category.OTHER,
            firstAt = dated.minOrNull() ?: 0L,
            latestAt = group.filterNot { it.minor }.mapNotNull { it.v.at }.maxOrNull() ?: dated.maxOrNull() ?: 0L,
            sites = reports.map { it.v.source.lowercase(Locale.US) }.distinct().size,
            filings = filings.size,
            minor = group.all { it.minor },
        )
    }
}
