package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.tag.HeadlineKind
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import java.util.IdentityHashMap
import java.util.Locale

/**
 * The stories of one stock's News tab as events.
 *
 * [NewsVersion.named] comes in empty, as do the tags and category of a web story: they are read here with the
 * facts, once per story, and kept between refreshes, because reading is most of the cost of grouping.
 */
class NewsList(private val symbol: String) {

    companion object {
        /** Stocks whose facts are kept, so going back to one does not read it all again. */
        const val KEPT = 3

        private val recent = object : LinkedHashMap<String, NewsList>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, NewsList>) = size > KEPT
        }

        /** The list of [symbol], new if [KEPT] others have been asked for since. Not to be held on to. */
        fun of(symbol: String): NewsList = synchronized(recent) { recent.getOrPut(symbol) { NewsList(symbol) } }
    }

    private class Read(val of: NewsVersion, val story: NewsVersion, val facts: Facts, val minor: Boolean)

    private val held = HashMap<String, Read>()
    private var names: SymbolLexicon? = null

    /** One entry per stored story, without reading anything: what is shown while [grouped] is first at work. */
    fun ungrouped(versions: List<NewsVersion>): List<NewsEvent> = versions.distinctBy { it.id }
        .groupBy { it.clusterId ?: it.id }.values
        .map { stored ->
            val members = stored.map { it.asShown() }
            val (filings, reports) = members.sortedWith(compareBy(nullsLast()) { it.at }).partition { it.feedKind.isNse }
            val headline = members.firstOrNull { it.id == it.clusterId } ?: members.first()
            val dated = members.mapNotNull { it.at }
            NewsEvent(
                versions = filings + reports,
                headline = headline,
                kind = headline.category,
                firstAt = dated.minOrNull() ?: 0L,
                latestAt = dated.maxOrNull() ?: 0L,
                sites = reports.map { it.source.lowercase(Locale.US) }.distinct().size,
                filings = filings.size,
                minor = false,
            )
        }
        .sortedWith(compareByDescending<NewsEvent> { it.latestAt }.thenBy { it.key })

    /** Slow the first time: keep it off the main thread. */
    @Synchronized
    fun grouped(versions: List<NewsVersion>, lexicon: SymbolLexicon): List<NewsEvent> {
        if (lexicon !== names) {
            held.clear()
            names = lexicon
        }
        val facts = IdentityHashMap<NewsVersion, Facts>()
        val folded = IdentityHashMap<NewsVersion, Boolean>()
        val stories = versions.distinctBy { it.id }.map { v ->
            // What the reader did with a story changes nothing that is read from it.
            val of = v.copy(clusterId = v.clusterId?.let { "" }, read = false, saved = false)
            val read = held[v.id]?.takeIf { it.of == of } ?: read(of, lexicon).also { held[v.id] = it }
            v.copy(named = read.story.named, tags = read.story.tags, category = read.story.category)
                .also {
                    facts[it] = read.facts
                    // A story the reader saved is never folded away.
                    folded[it] = read.minor && !v.saved
                }
        }
        return NewsGroups.of(stories, symbol, { folded.getValue(it) }, lexicon, factsOf = { facts.getValue(it) })
    }

    private fun read(v: NewsVersion, lexicon: SymbolLexicon): Read {
        val named = lexicon.match(v.title)
        val web = v.clusterId == null
        val story = v.copy(
            named = named,
            tags = if (web) named else v.tags,
            category = if (web) HeadlineKind.of(v.title, null, named.isNotEmpty()) else v.category,
        )
        return Read(v, story, EventFacts.of(story, symbol, lexicon), MinorStories.isMinor(story, symbol, lexicon))
    }
}

/** "NSE filing and 4 sites", followed by " · latest 2h ago" when [latest] is given. */
fun versionsLine(event: NewsEvent, latest: String? = null): String {
    val filings = when (event.filings) {
        0 -> null
        1 -> "NSE filing"
        else -> "${event.filings} NSE filings"
    }
    val sites = when (event.sites) {
        0 -> null
        1 -> "1 site"
        else -> "${event.sites} sites"
    }
    return listOfNotNull(filings, sites).joinToString(" and ") + latest?.let { " · latest $it" }.orEmpty()
}
