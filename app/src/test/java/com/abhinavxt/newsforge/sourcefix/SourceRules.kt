package com.abhinavxt.newsforge.sourcefix

import com.abhinavxt.newsforge.core.feed.DefaultFeeds
import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.FeedSource
import com.abhinavxt.newsforge.core.model.ParsedItem
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.news.NewsVersion
import com.abhinavxt.newsforge.core.notify.AlertNoise
import com.abhinavxt.newsforge.core.tag.InstrumentCsv
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.tag.StoryStocks
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import com.abhinavxt.newsforge.data.ingest.Ingest
import com.abhinavxt.newsforge.sourcefix.old.OldCategorizer
import com.abhinavxt.newsforge.sourcefix.old.OldSeedSymbols
import com.abhinavxt.newsforge.sourcefix.old.OldSymbolEntry
import com.abhinavxt.newsforge.sourcefix.old.OldSymbolLexicon
import java.io.File

/** A stored story as `pool.tsv` holds it. [stored] is the kind it was stored with. */
data class PoolStory(
    val id: String,
    val feedId: String,
    val feedKind: FeedKind,
    val title: String,
    val summary: String?,
    val sourceName: String,
    val stored: Category,
    val tier: SourceTier,
    val publishedAt: Long,
    val link: String,
) {
    val feed: FeedSource
        get() = DefaultFeeds.byId(feedId)?.copy(tier = tier) ?: FeedSource(feedId, feedId, "", tier, kind = feedKind)

    /** An exchange filing says its own kind, and the stored one is what it said. */
    val filingKind: Category? get() = stored.takeIf { feedKind.isNse }

    companion object {
        /**
         * Columns: id, clusterId, feedId, feedKind, title, summary, sourceName, category, tier, publishedAt,
         * fetchedAt, symbols, link. With [onlyOpenHalf], ids starting 8 to f are left unread: they are the
         * sealed half that the check set was drawn from.
         */
        fun load(file: File, onlyOpenHalf: Boolean): List<PoolStory> = load(file) { !onlyOpenHalf || it[0] in '0'..'7' }

        /** Only the rows of these [ids]; no other is read past its id. */
        fun load(file: File, ids: Set<String>): List<PoolStory> = load(file) { it in ids }

        private fun load(file: File, wanted: (String) -> Boolean): List<PoolStory> = file.useLines { lines ->
            lines.filter { it.isNotEmpty() && wanted(it.substringBefore('\t')) }
                .map { it.split("\t") }
                .filter { it.size >= 13 && it[9].toLongOrNull() != null }
                .map { c ->
                    PoolStory(
                        id = c[0],
                        feedId = c[2],
                        feedKind = FeedKind.valueOf(c[3]),
                        title = c[4],
                        summary = c[5].ifEmpty { null },
                        sourceName = c[6],
                        stored = Category.valueOf(c[7]),
                        tier = SourceTier.valueOf(c[8]),
                        publishedAt = c[9].toLong(),
                        link = c[12],
                    )
                }.toList()
        }
    }
}

data class Intake(val symbols: List<String>, val category: Category)

/** One side of the comparison. */
interface IntakeRules {
    fun tag(s: PoolStory): Intake

    /** Every company the headline names, subject or not. */
    fun named(title: String): List<String>

    /** What this side offers the alert policy as the stocks the headline names. */
    fun headlineSubjects(s: PoolStory): List<String> = emptyList()

    /** The stocks of [got] this side's alert policy treats the story as noise for. */
    fun noise(s: PoolStory, got: Intake): Set<String> = emptySet()

    /** The company list on this side. */
    fun knows(symbol: String): Boolean
}

/** Intake as it was at 45d9691a: the frozen lexicon, seeds and kind rules. */
class OldRules(companyCsv: String) : IntakeRules {
    private val entries = OldSeedSymbols.ENTRIES +
        InstrumentCsv.parse(companyCsv).map { OldSymbolEntry(it.symbol, it.name, it.aliases, it.sector, it.generated) }
    private val symbols = entries.map { it.symbol }.toSet()
    private val lexicon = OldSymbolLexicon(entries)

    override fun tag(s: PoolStory) = Intake(
        lexicon.match(listOfNotNull(s.title, s.summary).joinToString(" ")),
        s.filingKind ?: OldCategorizer.categorize(s.title, s.summary, s.feed.categoryHint),
    )

    override fun named(title: String) = lexicon.match(title)

    override fun knows(symbol: String) = symbol in symbols

    /** Where an old kind came from, for saying why an alert changed. */
    fun kindSource(s: PoolStory, kind: Category): String = when {
        s.filingKind != null -> "filing"
        OldCategorizer.categorize(s.title, s.summary) == Category.OTHER && s.feed.categoryHint == kind -> "feed hint"
        OldCategorizer.categorize(s.title, null) != kind -> "summary text"
        else -> "headline rule"
    }
}

/** Intake as the app does it now. */
class NewRules(companyCsv: String) : IntakeRules {
    val lexicon = SymbolLexicon(SeedSymbols.ENTRIES + InstrumentCsv.parse(companyCsv))

    override fun tag(s: PoolStory): Intake {
        val item = ParsedItem(
            s.title,
            s.link.ifEmpty { "https://x.test/${s.id}" },
            s.summary,
            s.publishedAt,
            sourceName = s.sourceName,
            categoryHint = s.filingKind,
        )
        val article = Ingest.toArticle(item, s.feed, s.publishedAt, lexicon)
        return Intake(article.symbols, article.category)
    }

    override fun named(title: String) = lexicon.match(title)

    override fun headlineSubjects(s: PoolStory) = StoryStocks.inHeadline(s.title, s.summary.takeUnless { s.feedKind.isNse }, lexicon)

    override fun noise(s: PoolStory, got: Intake) = AlertNoise.of(
        NewsVersion(
            s.id, s.id, s.title, s.summary, s.sourceName, s.link, s.publishedAt, got.category, s.tier, s.feedKind,
            named = named(s.title), tags = got.symbols, read = false, saved = false,
        ),
        lexicon,
    )

    override fun knows(symbol: String) = lexicon.knows(symbol)
}
