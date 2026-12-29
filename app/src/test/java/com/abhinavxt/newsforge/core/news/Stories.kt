package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.tag.Categorizer
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.tag.SymbolEntry
import com.abhinavxt.newsforge.core.tag.SymbolLexicon

internal val LEXICON = SymbolLexicon(SeedSymbols.ENTRIES + SymbolEntry("SBICARD", "SBI Cards and Payment Services", listOf("SBI Card")))

internal const val HOUR = 60L * 60 * 1000
internal const val DAY = 24 * HOUR
internal const val START = 1_797_000_000_000L

/** A web story unless [cluster] is given; categorised and tagged as the app would. */
internal fun story(
    title: String,
    at: Long? = START,
    id: String = title,
    cluster: String? = null,
    source: String = "Outlet of $id",
    detail: String? = null,
    link: String = "https://example.com/${id.hashCode()}",
    category: Category = Categorizer.categorize(title, detail),
    kind: FeedKind = FeedKind.RSS,
    tags: List<String> = emptyList(),
) = NewsVersion(
    id = id, clusterId = cluster, title = title, detail = detail, source = source, link = link, at = at,
    category = category, tier = if (kind.isNse) SourceTier.OFFICIAL else SourceTier.WIRE, feedKind = kind,
    named = LEXICON.match(title), tags = tags, read = false, saved = false,
)

internal fun filing(title: String, detail: String, at: Long = START, symbol: String = "BEL", id: String = "$title $detail") =
    story(title, at, id = id, cluster = id, source = "NSE", detail = detail, kind = FeedKind.NSE_ANNOUNCEMENT, tags = listOf(symbol))

internal fun group(vararg versions: NewsVersion, symbol: String = "BEL") =
    NewsGroups.of(versions.toList(), symbol, lexicon = LEXICON)

internal fun facts(v: NewsVersion, symbol: String = "BEL") = EventFacts.of(v, symbol, LEXICON)
