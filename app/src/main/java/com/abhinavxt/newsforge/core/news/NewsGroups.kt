package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.dedupe.Headline
import com.abhinavxt.newsforge.core.dedupe.Similarity
import com.abhinavxt.newsforge.core.dedupe.UrlCanonicalizer
import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.quote.EarningsHistory
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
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
internal enum class Against { ALONE, STANCE, COMPANY, ROUND_UP, PERIOD, DAY, AMOUNT, CUSTOMER, NUMBER, STAKE }

/** A reason to think they are, best first. */
internal enum class Evidence { SAME, WORDS, RESULTS, KIND_AMOUNT, AMOUNT_WORDS }

/**
 * Groups stories about one event for display. A wrong merge is worse than a missed one, so any
 * contradiction keeps two stories apart and joining needs evidence besides.
 */
object NewsGroups {

    private const val WINDOW_MS = 72L * 60 * 60 * 1000
    private const val RESULTS_WINDOW_MS = EarningsHistory.SAME_EVENT_DAYS * 24L * 60 * 60 * 1000

    private class Item(val v: NewsVersion, val facts: Facts, val minor: Boolean)

    /** @return the events, the one with the latest story first. */
    fun of(
        versions: List<NewsVersion>,
        symbol: String,
        isMinor: (NewsVersion) -> Boolean = { false },
        lexicon: SymbolLexicon = SeedSymbols.LEXICON,
    ): List<NewsEvent> {
        val items = withoutCopies(versions)
            .sortedWith(compareBy<NewsVersion, Long?>(nullsLast()) { it.at }.thenBy { it.link }.thenBy { it.id })
            .map { Item(it, EventFacts.of(it, symbol, lexicon), isMinor(it)) }
        val groups = ArrayList<MutableList<Item>>()
        for (item in items) {
            val fits = if (item.facts.alone) {
                emptyList()
            } else {
                groups.mapNotNull { group -> fit(item, group)?.let { group to it } }
            }
            // Fitting two events that cannot be one means it is not clear which it reports.
            val unclear = fits.indices.any { i ->
                (i + 1 until fits.size).any { j -> clash(fits[i].first, fits[j].first) }
            }
            // minByOrNull keeps the earlier group on a tie.
            val best = if (unclear) null else fits.minByOrNull { it.second }?.first
            if (best != null) best.add(item) else groups.add(mutableListOf(item))
        }
        return groups.map(::event).sortedWith(compareByDescending<NewsEvent> { it.latestAt }.thenBy { it.key })
    }

    private fun fit(item: Item, group: List<Item>): Evidence? {
        val first = group.first()
        val at = item.v.at
        val start = first.v.at
        val dated = at != null && start != null
        if (dated) {
            val window = if (item.facts.report && first.facts.report) RESULTS_WINDOW_MS else WINDOW_MS
            if (at!! - start!! > window) return null
        }
        var best: Evidence? = null
        for (member in group) {
            if (against(item.facts, member.facts).isNotEmpty()) return null
            val found = evidence(item.v, item.facts, member.v, member.facts) ?: continue
            // Without a date nothing but the same words places a story.
            if (!dated && item.facts.headline != member.facts.headline) continue
            if (best == null || found < best) best = found
        }
        return best
    }

    private fun clash(a: List<Item>, b: List<Item>): Boolean =
        a.any { x -> b.any { y -> against(x.facts, y.facts).isNotEmpty() } }

    internal fun against(a: Facts, b: Facts): Set<Against> {
        val found = LinkedHashSet<Against>(0)
        if (a.alone || b.alone) found += Against.ALONE
        if (a.stance != b.stance) found += Against.STANCE
        val ours = a.named.toSet()
        val theirs = b.named.toSet()
        if (ours.none { it in theirs } || (a.named.first() != b.named.first() && ours != theirs)) found += Against.COMPANY
        if (ours.size >= 4 || theirs.size >= 4) found += Against.ROUND_UP
        val p = a.period
        val q = b.period
        if (p != null && q != null && (p.quarter != q.quarter || (p.fy != null && q.fy != null && p.fy != q.fy))) {
            found += Against.PERIOD
        }
        if (disjoint(a.days, b.days)) found += Against.DAY
        // One results report may lead with profit and another with sales.
        if (!(a.report && b.report) && a.lead.any { (currency, money) -> b.lead[currency]?.let { !overlaps(money, it) } == true }) {
            found += Against.AMOUNT
        }
        if (a.customer != null && b.customer != null && !same(a.customer, b.customer)) found += Against.CUSTOMER
        if (disjoint(a.numbers, b.numbers)) found += Against.NUMBER
        if (disjoint(a.percents, b.percents) && (a.stakes || b.stakes)) found += Against.STAKE
        return found
    }

    private val Facts.stakes: Boolean get() = category == Category.MERGER || category == Category.BLOCK_DEAL

    internal fun evidence(x: NewsVersion, a: Facts, y: NewsVersion, b: Facts): Evidence? {
        // Two filings share a form name and boilerplate whatever they report, so words alone say little.
        val filings = a.filing && b.filing
        val sameWords = a.headline.isNotEmpty() && a.headline == b.headline
        val shared = a.words.count { it in b.words }
        val amount = a.lead.any { (currency, money) -> b.lead[currency]?.let { close(money.low, it.low) && close(money.high, it.high) } == true }
        return when {
            sameWords || (x.clusterId != null && x.clusterId == y.clusterId) -> Evidence.SAME
            !filings && a.words.size >= 4 && b.words.size >= 4 &&
                Similarity.containment(a.words, b.words) >= 0.60 && Similarity.jaccard(a.words, b.words) >= 0.40 -> Evidence.WORDS
            a.report && b.report -> Evidence.RESULTS
            x.category == y.category && x.category != Category.OTHER && amount -> Evidence.KIND_AMOUNT
            amount && shared >= 3 -> Evidence.AMOUNT_WORDS
            else -> null
        }
    }

    private fun disjoint(a: Set<String>, b: Set<String>) = a.isNotEmpty() && b.isNotEmpty() && a.none { it in b }

    private fun close(a: Double, b: Double) = abs(a - b) <= 0.02 * maxOf(a, b)

    private fun overlaps(a: Money, b: Money) = (a.low <= b.high && b.low <= a.high) || close(a.high, b.low) || close(b.high, a.low)

    /** One name within the other, or one written as the other's initials. Sharing a word is not enough: two railways do. */
    private fun same(a: Customer, b: Customer) =
        a.words.containsAll(b.words) || b.words.containsAll(a.words) ||
            a.initials.any { it in b.words } || b.initials.any { it in a.words }

    /** Drops a web story that is the same article as a stored one. */
    private fun withoutCopies(versions: List<NewsVersion>): List<NewsVersion> {
        val stored = versions.filter { it.clusterId != null }
        val links = stored.mapTo(HashSet()) { UrlCanonicalizer.canonicalize(it.link) }
        val told = stored.mapTo(HashSet()) { it.source.lowercase(Locale.US) to Headline.tokenSet(it.title) }
        return versions.filter {
            it.clusterId != null || (
                UrlCanonicalizer.canonicalize(it.link) !in links &&
                    (it.source.lowercase(Locale.US) to Headline.tokenSet(it.title)) !in told
                )
        }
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
