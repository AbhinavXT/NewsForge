package com.abhinavxt.newsforge.data.ingest

import com.abhinavxt.newsforge.core.dedupe.Headline
import com.abhinavxt.newsforge.core.dedupe.UrlCanonicalizer
import com.abhinavxt.newsforge.core.model.FeedSource
import com.abhinavxt.newsforge.core.model.ParsedItem
import com.abhinavxt.newsforge.core.tag.Categorizer
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.tag.SectorMap
import com.abhinavxt.newsforge.core.tag.StoryStocks
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import com.abhinavxt.newsforge.data.model.NewArticle
import java.security.MessageDigest
import java.util.Locale

/**
 * Turns a parsed feed entry into a storable article.
 *
 * This is the point where the pipeline order is enforced: canonicalise, tag, categorise —
 * and only then can the caller cluster, because clustering needs the symbols.
 */
object Ingest {

    /**
     * How far ahead of the fetch a publisher's timestamp is allowed to be.
     *
     * Feeds do emit future dates, sometimes by hours. Left alone those items would sit
     * permanently at the top of the feed, because the ranker clamps negative age to zero
     * and so scores them at full recency forever. Clamping here rather than in the ranker
     * means the stored value is honest about when we could first have known.
     */
    private const val MAX_FUTURE_SKEW_MS = 0L

    /**
     * Oldest timestamp accepted before falling back to fetch time.
     *
     * Some feeds emit an epoch-zero or otherwise broken date on every item. Storing those
     * as 1970 buries them below the retention cutoff and they are effectively dropped.
     */
    private const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000

    fun toArticle(
        item: ParsedItem,
        feed: FeedSource,
        fetchedAtMillis: Long,
        lexicon: SymbolLexicon = SeedSymbols.LEXICON,
        sectors: SectorMap = SeedSymbols.SECTORS,
    ): NewArticle {
        val canonicalUrl = UrlCanonicalizer.canonicalize(item.link)
        val text = listOfNotNull(item.title, item.summary).joinToString(" ")
        val published = resolvePublishedAt(item.publishedAtMillis, fetchedAtMillis)
        val symbols = StoryStocks.of(item.title, item.summary, feed.kind, lexicon)

        return NewArticle(
            id = idFor(canonicalUrl),
            feedId = feed.id,
            title = item.title,
            summary = item.summary?.take(MAX_SUMMARY_CHARS),
            link = item.link,
            canonicalUrl = canonicalUrl,
            // Prefer the outlet named inside the entry over the feed we happened to poll:
            // for a Google News query feed the latter is meaningless to a reader.
            sourceName = item.sourceName?.takeIf { it.isNotBlank() } ?: feed.name,
            // The item's own hint outranks the text rules, which outrank the feed's.
            // An exchange filing says what it is; a headline has to be read.
            category = item.categoryHint
                ?: Categorizer.categorize(item.title, item.summary, feed.categoryHint),
            tier = feed.tier,
            feedKind = feed.kind,
            publishedAt = published,
            fetchedAt = fetchedAtMillis,
            hadPublishedDate = item.publishedAtMillis != null,
            tokens = Headline.tokenSet(item.title),
            symbols = symbols,
            // Both mechanisms, not either: a story can name a bank and still be about
            // rates, and a duty change names no company at all while being the most
            // important thing that happened to a whole basket.
            // Sector filters read wider: every company named counts, subject or not.
            sectors = sectors.sectorsFor((symbols + lexicon.match(text)).distinct(), text).map { it.name },
        )
    }

    /**
     * A real date from over a month ago. Such a story is left out, not stamped as new: a feed
     * abandoned in 2024 otherwise arrives as this morning's news. Dates before 2000 are broken
     * clocks, which [resolvePublishedAt] handles.
     */
    fun isOld(published: Long?, fetchedAtMillis: Long): Boolean =
        published != null && published in YEAR_2000_MS until fetchedAtMillis - MAX_AGE_MS

    private const val YEAR_2000_MS = 946_684_800_000L

    internal fun resolvePublishedAt(published: Long?, fetchedAtMillis: Long): Long {
        if (published == null) return fetchedAtMillis
        if (published > fetchedAtMillis + MAX_FUTURE_SKEW_MS) return fetchedAtMillis
        if (published < fetchedAtMillis - MAX_AGE_MS) return fetchedAtMillis
        return published
    }

    /**
     * Stable primary key derived from the canonical URL.
     *
     * The URL rather than the title, because outlets edit headlines in place after
     * publishing; keying on the title would fork one article into several rows over the
     * course of a morning.
     */
    /**
     * Longest summary stored.
     *
     * Feeds put entire articles in the description field, and a few hundred of those in
     * one query is megabytes moving through a two-megabyte cursor window — which is not a
     * gradual slowdown but a hard read failure partway down the list.
     *
     * Comfortably above what any screen renders: the card shows two lines and the sheet
     * truncates at 320 characters, so this keeps a margin for the sheet without keeping
     * the article. Anything longer is what Open is for.
     */
    const val MAX_SUMMARY_CHARS = StoryStocks.SUMMARY_CHARS

    fun idFor(canonicalUrl: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonicalUrl.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(ID_LENGTH)
        for (i in 0 until ID_LENGTH / 2) {
            hex.append(String.format(Locale.US, "%02x", digest[i]))
        }
        return hex.toString()
    }

    /** 24 hex chars is 96 bits — collision-free at any store size this app will reach. */
    private const val ID_LENGTH = 24
}
