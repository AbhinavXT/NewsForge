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
    /** Of the page's company, not one that only mentions it: see [AboutStock]. */
    val about: Boolean = true,
) {
    val key: String get() = headline.id
}

/** A reason two stories cannot be about one event. */
internal enum class Against {
    ALONE, STANCE, COMPANY, ROUND_UP, PERIOD, DAY, DIRECTION, PERCENT, AMOUNT, CUSTOMER, NUMBER, OUTLOOK, UNIT,
    ITEM, PLACE, AUTHORITY, STAGE, POST, DEAL, PAYOUT,

    /** Two kinds of happening, such as an order and a loan. */
    HAPPENING,

    /** An incident at another plant or part of the company. */
    SITE,

    /** The first tranche and the last. */
    PART,

    /** Moves of the share price on two trading days, or in two directions. */
    SESSION,

    /** The results, and what they did to the share price. */
    PRICE,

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

    /** Two reports of one day's move of the share price, giving the same reason or none. */
    MOVE,

    /** The same percentage and three telling words, such as one limit in one bill. */
    PERCENT_WORDS, KIND_AMOUNT, AMOUNT_WORDS, KIND_ITEM
}

/**
 * Groups stories about one event for display. A wrong merge is worse than a missed one, so a story joins
 * only with [Evidence] that it tells of the group's first story, and with nothing [Against] any story in it.
 * Agreement on the facts outweighs different wording; it never outweighs a different fact.
 */
object NewsGroups {

    private val SPACES = Regex("[\\s\\p{Z}]+")
    private const val DIVIDERS = "-–—|"
    private const val START_MARKS = " .,;:!…\"'“”‘’"

    /** Not the question mark: "X to buy Y?" says less than "X to buy Y". */
    private const val END_MARKS = "$START_MARKS।$DIVIDERS"
    private val ARTICLE = Regex("^https?://[^/?#]+(?:/[^?#]|/?\\?.)")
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
        /** A caller that keeps what it has read passes it here. */
        factsOf: (NewsVersion) -> Facts = { EventFacts.of(it, symbol, lexicon) },
    ): List<NewsEvent> {
        // Reading a story is most of the work, so each is read once.
        val read = IdentityHashMap<NewsVersion, Facts>()
        val facts = { v: NewsVersion -> read.getOrPut(v) { factsOf(v) } }
        val items = withoutCopies(versions)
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
        if (a.customer != null && b.customer != null && !a.customer.same(b.customer)) found += Against.CUSTOMER
        if (strangers(a.orderers.map { it.who }, b.orderers.map { it.who }) || strangers(a.orderers.sure(), listOfNotNull(b.customer)) ||
            strangers(b.orderers.sure(), listOfNotNull(a.customer))
        ) {
            found += Against.CUSTOMER
        }
        if (a.moves.isNotEmpty() && b.moves.isNotEmpty() && a.moves.none { x -> b.moves.any { near(x, it) } }) found += Against.FIGURE
        if (disjoint(a.numbers, b.numbers)) found += if (countOtherThings(a, b)) Against.FIGURE else Against.NUMBER
        if (!within(a.item, b.item)) found += Against.ITEM
        if (a.changes.isNotEmpty() && b.changes.isNotEmpty() && a.changes.none { x -> b.changes.any { x.fits(it) } }) found += Against.POST
        if (a.deal != null && b.deal != null && a.deal.differs(b.deal)) found += Against.DEAL
        if (a.trade.differs(b.trade)) found += Against.DEAL
        if (disjoint(a.ordinals, b.ordinals)) found += Against.PART
        if (!within(a.sites, b.sites)) found += Against.SITE
        if (a.toll.any { (who, n) -> b.toll[who]?.let { it != n } == true }) found += Against.NUMBER
        if (a.price != null && b.price != null && (disjoint(a.price.ways, b.price.ways) || (a.price.session != null && b.price.session != null && a.price.session != b.price.session))) {
            found += Against.SESSION
        }
        if (a.onResults && b.onResults && (a.price == null) != (b.price == null)) found += Against.PRICE
        if (a.payout != null && b.payout != null && (disjoint(a.payout.of, b.payout.of) || disjoint(a.payout.type, b.payout.type))) {
            found += Against.PAYOUT
        }
        if (!within(a.places, b.places)) found += Against.PLACE
        if (disjoint(a.authorities, b.authorities)) found += Against.AUTHORITY
        val otherKinds = a.happening != b.happening
        if (otherKinds && a.happening != null && b.happening != null) found += Against.HAPPENING
        // Only a bond's story is read for a plan, so beside another kind that says nothing.
        if (if (otherKinds) a.stage - "planned" != b.stage - "planned" else a.stage != b.stage) found += Against.STAGE
        if ((a.report || b.report) && a.forward != b.forward) found += Against.OUTLOOK
        if (results && !a.filing && !b.filing && a.units != b.units) found += Against.UNIT
        // Results are worded every which way, and are matched by company and quarter instead.
        // One customer written two ways is not a difference.
        val customer = if (a.customer != null && b.customer != null && a.customer.same(b.customer)) {
            a.customer.words + a.customer.initials + b.customer.words + b.customer.initials
        } else {
            emptySet()
        }
        val left = a.telling - customer
        val right = b.telling - customer
        if (!results && !within(left, right)) found += Against.TELLING
        return found
    }

    private fun List<Orderer>.sure() = filter { it.sure }.map { it.who }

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
            sameMove(a, b) -> Evidence.MOVE
            amount && (sameKind(x, a, y, b) || sameHappening(a, b)) -> Evidence.KIND_AMOUNT
            amount && shared >= 3 -> Evidence.AMOUNT_WORDS
            !filings && sameHappening(a, b) && a.item.isNotEmpty() && a.item == b.item -> Evidence.KIND_ITEM
            else -> null
        }
    }

    private fun sameMove(a: Facts, b: Facts) = a.price?.session != null && b.price?.session != null && a.saysWho && b.saysWho &&
        a.moves.any { x -> b.moves.any { near(x, it) } } && a.cause == b.cause && a.telling == b.telling && a.onResults == b.onResults && a.happening == b.happening

    private fun sameHappening(a: Facts, b: Facts) = a.happening != null && a.happening != Happening.LOAN && a.happening == b.happening

    /** Agreement strong enough to outweigh different wording. Results are matched by company and quarter instead. */
    private fun agree(a: Facts, b: Facts): Evidence? = when {
        (a.filing && b.filing) || (a.report && b.report) -> null
        sameHappening(a, b) && agreements(a, b) >= 2 -> Evidence.FACTS
        sameHappening(a, b) && incident(a, b) -> Evidence.INCIDENT
        a.changes.any { x -> b.changes.any { x.matches(it) } } -> Evidence.POST
        a.deal != null && b.deal != null && a.deal.matches(b.deal) -> Evidence.DEAL
        a.payout != null && b.payout != null && (sameAmount(a, b) || a.days.any { it in b.days }) -> Evidence.PAYOUT
        a.price != null && b.price != null && a.onResults && b.onResults && a.saysWho && b.saysWho && within(a.cause, b.cause) -> Evidence.CAUSE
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
        if (a.trade.agrees(b.trade)) others++
        if (a.period != null && a.period == b.period) others++
        if (a.named.toSet().intersect(b.named.toSet()).size >= 2) others++
        if (a.places.any { it in b.places }) others++
        if (a.authorities.any { it in b.authorities }) others++
        if (a.item.any { it in b.item } || a.telling.any { it in b.telling && !a.happening!!.says(it) }) others++
        return figures + others
    }

    /** [customer] is the other story's too, wherever in the headline it stands. */
    private fun mentions(customer: Customer?, b: Facts) = customer != null &&
        (b.customer?.let { customer.same(it) } == true || b.words.containsAll(customer.words) || customer.initials.any { it in b.words })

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

    /** "Nearly 5%" and "4.8%". */
    private fun near(a: Double, b: Double) = abs(a - b) <= 0.15 * maxOf(a, b) && abs(a - b) <= 0.5

    /**
     * Drops a web story that is the same article as a stored one: the same link, or the same outlet with
     * the same title within a day. Anything short of that stays, as nothing may be hidden.
     */
    private fun withoutCopies(versions: List<NewsVersion>): List<NewsVersion> {
        val stored = versions.filter { it.clusterId != null }
        val links = stored.mapNotNullTo(HashSet()) { articleLink(it) }
        val told = stored.groupBy { it.source.lowercase(Locale.US) to bareTitle(it) }
        fun copy(web: NewsVersion): Boolean {
            if (articleLink(web) in links) return true
            val title = bareTitle(web)
            val at = web.at
            if (title.isEmpty() || at == null) return false
            return told[web.source.lowercase(Locale.US) to title].orEmpty().any { it.at != null && abs(it.at - at) <= COPY_MS }
        }
        return versions.filter { it.clusterId != null || !copy(it) }
    }

    /** Null for no link and for an outlet's front page, which many stories share. */
    private fun articleLink(v: NewsVersion): String? = UrlCanonicalizer.canonicalize(v.link).takeIf { ARTICLE.containsMatchIn(it) }

    /** Its title but for case, spacing, the marks at its ends and the outlet's name after it. Every word and digit counts. */
    private fun bareTitle(v: NewsVersion): String {
        fun tidy(s: String) = s.lowercase(Locale.US).replace(SPACES, " ").trimStart { it in START_MARKS }.trimEnd { it in END_MARKS }
        val title = tidy(v.title)
        val outlet = tidy(v.source)
        val rest = title.removeSuffix(outlet)
        // Only after a dash or bar is it the outlet's name and not a word of the headline.
        return if (outlet.isNotEmpty() && rest != title && rest.trimEnd().lastOrNull()?.let { it in DIVIDERS } == true) tidy(rest) else title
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
        // Only now, so that the kinds shown change nothing in how stories group.
        val shown = ordered.map { it.v.asShown() }
        return NewsEvent(
            versions = shown,
            headline = shown[ordered.indexOf(headline)],
            kind = shown.firstOrNull { it.category != Category.OTHER }?.category ?: Category.OTHER,
            firstAt = dated.minOrNull() ?: 0L,
            latestAt = group.filterNot { it.minor }.mapNotNull { it.v.at }.maxOrNull() ?: dated.maxOrNull() ?: 0L,
            sites = reports.map { it.v.source.lowercase(Locale.US) }.distinct().size,
            filings = filings.size,
            minor = group.all { it.minor },
            about = AboutStock.entry(group.map { it.facts.about }),
        )
    }
}
