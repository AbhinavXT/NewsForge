package com.abhinavxt.newsforge.data.ingest

import com.abhinavxt.newsforge.core.feed.DefaultFeeds
import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.feed.NseFilings
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.FeedSource
import com.abhinavxt.newsforge.core.model.ParsedItem
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.tag.Categorizer
import com.abhinavxt.newsforge.core.tag.HeadlineKind
import com.abhinavxt.newsforge.core.news.displayKind
import com.abhinavxt.newsforge.core.news.story
import com.abhinavxt.newsforge.core.tag.InstrumentCsv
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import com.abhinavxt.newsforge.core.tag.SymbolRenames
import com.abhinavxt.newsforge.core.tag.TataMotors
import com.abhinavxt.newsforge.data.model.NewArticle
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Wrong stocks and wrong kinds, counted on real stories labelled by hand. Run it
 * before and after a change to tagging and compare. It only checks that the
 * News tab keeps each kind as stored. Skipped unless `NEWS_SAMPLE_DIR` holds the labels.
 *
 * `tag-labels.tsv`: id, folder, symbol file, feed kind, feed, stored category, title, filing text,
 * summary found, summary, fair kinds, stored stocks as `SYMBOL=code:role`.
 * Codes: S subject, M only mentioned, W wrong, U cannot tell. `U>x` was unclear from the headline and
 * settled as x from the summary; `?` as the fair kind means unclear.
 * `tag-equity.csv`: NSE's company list, as the app reads it.
 */
class TagSampleTest {

    private class Stock(val code: String, val role: String, val byHeadline: String)

    private class Story(c: List<String>) {
        val kind = FeedKind.valueOf(c[3])
        val feed = c[4]
        val stored = Category.valueOf(c[5])
        val title = c[6]
        val filing = c[7]
        val summary = c[9]
        val fair = c[10].split(",").filter { it != "?" }.map(Category::valueOf)
        val stocks: Map<String, Stock> = c[11].split(",").filter { it.isNotEmpty() }.associate {
            val (symbol, value) = it.split("=")
            val code = value.substringBefore(':')
            symbol to Stock(code.substringAfter('>'), value.substringAfter(':', ""), code.substringBefore('>'))
        }

        /** The label of [symbol], which may be filed under the name NSE had before. */
        fun label(symbol: String): Stock? = stocks[symbol] ?: stocks.entries.firstOrNull { symbol in names(it.key) }?.value

        /** The symbols a label under [labelled] is met by. */
        fun names(labelled: String): Set<String> = if (labelled == "TATAMOTORS") {
            setOf(labelled, TataMotors.PASSENGER, TataMotors.COMMERCIAL)
        } else {
            setOf(labelled, SymbolRenames.current(labelled))
        }
    }

    private companion object {
        /** A summary this long was probably cut when stored, so the feed's own went further. */
        const val CUT = Ingest.MAX_SUMMARY_CHARS - 1
    }

    private class Count {
        private val n = sortedMapOf<String, Int>()
        fun add(key: String) = n.merge(key, 1, Int::plus)
        override fun toString() = n.entries.joinToString(" ") { "${it.key}=${it.value}" }
    }

    @Test
    fun `tagging errors on the labelled sample`() {
        val path = System.getenv("NEWS_SAMPLE_DIR") ?: System.getProperty("newsSampleDir")
        assumeTrue(path != null && File(path, "tag-labels.tsv").isFile && File(path, "tag-equity.csv").isFile)
        val lexicon = SymbolLexicon(SeedSymbols.ENTRIES + InstrumentCsv.parse(File(path, "tag-equity.csv").readText()))
        val stories = File(path, "tag-labels.tsv").readLines().filter { it.isNotEmpty() }.map { Story(it.split("\t")) }

        report("stored", stories, lexicon) { it.stocks.keys to it.stored }
        report("current", stories, lexicon) {
            val now = tag(it, lexicon)
            // The News tab must show a newly stored row as it was stored.
            val row = story(it.title, category = now.category, kind = it.kind)
            assertEquals(it.title, now.category, displayKind(row.copy(named = lexicon.match(it.title))))
            assertEquals(it.title, now.category, displayKind(row))
            now.symbols to now.category
        }
    }

    /** The story through the app's own intake, with the stored (cut) summary standing for the feed's. */
    private fun tag(s: Story, lexicon: SymbolLexicon): NewArticle {
        val hint = if (s.kind.isNse) NseFilings.categoryOf(s.title.substringAfter(" — "), s.filing) else null
        val feed = DefaultFeeds.byId(s.feed) ?: FeedSource(s.feed, s.feed, "", SourceTier.AGGREGATOR, kind = s.kind)
        val summary = s.filing.ifEmpty { s.summary }.ifEmpty { null }
        return Ingest.toArticle(ParsedItem(s.title, "https://x.test/a", summary, categoryHint = hint), feed, 0L, lexicon)
    }

    private fun report(
        name: String,
        stories: List<Story>,
        lexicon: SymbolLexicon,
        tagged: (Story) -> Pair<Collection<String>, Category>,
    ) {
        val tags = Count()
        val storiesBy = Count()
        val stockCause = Count()
        val kinds = Count()
        val kindCause = Count()
        // What a fix that stops reading the summary or the feed hint would lose.
        val rightBy = Count()
        for (s in stories) {
            val (symbols, category) = tagged(s)
            var bad = false
            var unsure = false
            for (symbol in symbols) {
                val label = s.label(symbol)
                val code = label?.code ?: "new"
                tags.add(code)
                if (code == "new") println("$name NEW $symbol: ${s.title.take(90)}")
                if (code == "S") rightBy.add(if (symbol in lexicon.match(s.title)) "stockFromTitle" else "stockNotFromTitle")
                if (label?.byHeadline == "U") tags.add("unclearFromHeadline")
                if (code == "U") unsure = true
                if (code != "M" && code != "W") continue
                bad = true
                val from = when {
                    symbol in lexicon.match(s.title) -> "title"
                    symbol in lexicon.match(s.summary) -> "summary"
                    s.summary.length >= CUT -> "pastStoredSummary"
                    else -> "notReproduced"
                }
                stockCause.add("$code/$from/${label!!.role}")
                println("$name STOCK $code $from ${label.role} $symbol: ${s.title.take(90)}")
            }
            if (symbols.isNotEmpty()) {
                storiesBy.add("tagged")
                if (bad) storiesBy.add("withMentionedOrWrong") else if (unsure) storiesBy.add("unclear")
                if (symbols.any { s.label(it)?.code == "W" }) storiesBy.add("withWrong")
            }
            s.stocks.forEach { (symbol, label) ->
                if (label.code == "S" && s.names(symbol).none { it in symbols }) {
                    tags.add("subjectLost")
                    println("$name LOST $symbol: ${s.title.take(90)}")
                }
            }

            if (s.fair.isEmpty()) {
                kinds.add("unclear")
                continue
            }
            kinds.add("judged")
            if (category != Category.OTHER) kinds.add("specific")
            if (category in s.fair) {
                if (category != Category.OTHER) rightBy.add("kind/" + causeOf(s, category))
                continue
            }
            val type = if (category == Category.OTHER) "missed" else "wrongSpecific"
            kinds.add(type)
            val cause = causeOf(s, category)
            kindCause.add("$category/$cause")
            println("$name KIND $category>${s.fair.first()} $cause ${s.feed}: ${s.title.take(90)}")
        }
        println("$name TAGS $tags")
        println("$name STORIES $storiesBy")
        println("$name STOCK CAUSES $stockCause")
        println("$name KINDS $kinds")
        println("$name KIND CAUSES $kindCause")
        println("$name RIGHT BY $rightBy")
    }

    private fun causeOf(s: Story, category: Category): String = when {
        category == Category.OTHER -> "noRule"
        s.kind.isNse -> "filing"
        HeadlineKind.of(s.title, null, true) == category -> "titleRule"
        Categorizer.categorize(s.title, s.filing.ifEmpty { s.summary }) == category -> "summaryText"
        DefaultFeeds.byId(s.feed)?.categoryHint == category -> "feedHint"
        else -> "notReproduced"
    }
}
