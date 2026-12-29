package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.tag.InstrumentCsv
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Grouping measured on real headlines labelled by hand. The sample stays on the machine that made it
 * (`NEWS_SAMPLE_DIR`), so this is skipped where that is missing. `NEWS_SAMPLE_HALF=A` runs that half alone:
 * no story, label or figure of the other is read or printed.
 *
 * `<SYMBOL>.tsv`: id, cluster, time, outlet, feed kind, tier, category, feed, tags, title, filing text, link.
 * `labels.tsv`: symbol, half, id, row, event, other fair event, minor, broker call.
 * `lexicon.csv`: further companies, in the shape of NSE's list.
 */
class NewsSampleTest {

    private class Label(val half: String, val event: String, val other: String, val minor: Boolean) {
        /** With [lenient], an unsure story may sit with either of its two events. */
        fun with(o: Label, lenient: Boolean): Boolean = event == o.event ||
            (lenient && (other.names(o.event) || o.other.names(event) || other.split(",").any { o.other.names(it) }))

        private fun String.names(e: String) = e.isNotEmpty() && e in split(",")
    }

    private class Figures {
        var stories = 0
        var groups = 0
        var merged = 0
        var mixed = 0
        var pairs = 0
        var wrong = 0
        var same = 0
        var missed = 0
        var dropped = 0
        var droppedWrongly = 0
        var events = 0

        /** The same without the stories marked minor. */
        var mainEntries = 0
        var mainEvents = 0
        override fun toString() =
            "stories=$stories entries=$groups events=$events (not minor: entries=$mainEntries events=$mainEvents) merged=$merged mixedEntries=$mixed pairsTogether=$pairs " +
                "wrongPairs=$wrong (${share(wrong, pairs)}) sameEventPairs=$same missed=$missed (${share(missed, same)}) " +
                "dropped=$dropped droppedWrongly=$droppedWrongly"

        private fun share(n: Int, of: Int) = if (of == 0) "-" else "%.1f%%".format(100.0 * n / of)
    }

    @Test
    fun `grouping stays within its limits on the labelled sample`() {
        val path = System.getenv("NEWS_SAMPLE_DIR") ?: System.getProperty("newsSampleDir")
        assumeTrue(path != null && File(path, "labels.tsv").isFile)
        val dir = File(path!!)
        val more = File(dir, "lexicon.csv").takeIf { it.isFile }?.let { InstrumentCsv.parse(it.readText()) }.orEmpty()
        val lexicon = SymbolLexicon(SeedSymbols.ENTRIES + more)

        val only = System.getenv("NEWS_SAMPLE_HALF")?.takeIf { it.isNotBlank() }
        val labels = File(dir, "labels.tsv").readLines().map { it.split("\t") }
            .filter { only == null || it[1] == only }
            .groupBy { it[0] }
            .mapValues { (_, rows) -> rows.associate { it[2] to Label(it[1], it[4], it[5], it[6] == "1") } }

        val figures = sortedMapOf<String, Figures>()
        val detail = StringBuilder()
        for ((symbol, byId) in labels) {
            val stories = File(dir, "$symbol.tsv").readLines().map { read(it.split("\t"), lexicon) }
            val events = NewsGroups.of(stories, symbol, lexicon = lexicon)
            val kept = events.flatMap { it.versions }.map { it.id }.toSet()
            val half = byId.values.first().half
            for (lenient in listOf(false, true)) {
                for (name in listOf(half, "ALL")) {
                    val f = figures.getOrPut("$name ${if (lenient) "unsure-either-way" else "strict"}") { Figures() }
                    f.stories += stories.size
                    f.groups += events.size
                    f.events += byId.values.map { it.event }.distinct().size
                    f.mainEntries += events.count { e -> e.versions.any { !byId.getValue(it.id).minor } }
                    f.mainEvents += byId.values.filterNot { it.minor }.map { it.event }.distinct().size
                    val groupOf = HashMap<String, Int>()
                    events.forEachIndexed { g, e -> e.versions.forEach { groupOf[it.id] = g } }
                    for (e in events) {
                        if (e.versions.size < 2) continue
                        f.merged++
                        var bad = false
                        for (i in e.versions.indices) for (j in i + 1 until e.versions.size) {
                            f.pairs++
                            if (!byId.getValue(e.versions[i].id).with(byId.getValue(e.versions[j].id), lenient)) {
                                f.wrong++
                                bad = true
                            }
                        }
                        if (bad) f.mixed++
                    }
                    for (i in stories.indices) for (j in i + 1 until stories.size) {
                        val a = byId.getValue(stories[i].id)
                        val b = byId.getValue(stories[j].id)
                        if (a.event != b.event || (lenient && (a.other + b.other).isNotEmpty())) continue
                        val x = groupOf[stories[i].id] ?: continue
                        val y = groupOf[stories[j].id] ?: continue
                        f.same++
                        if (x != y) f.missed++
                    }
                    for (s in stories.filter { it.id !in kept }) {
                        f.dropped++
                        val label = byId.getValue(s.id)
                        if (stories.none { it.id in kept && it.source.equals(s.source, true) && byId.getValue(it.id).with(label, lenient) }) {
                            f.droppedWrongly++
                        }
                    }
                }
            }
            // The events told most often, as the reader sees them: in how many entries.
            byId.entries.groupBy { it.value.event }.filterValues { it.size >= 10 }.forEach { (event, told) ->
                val ids = told.map { it.key }.toSet()
                val entries = events.map { e -> e.versions.count { it.id in ids } }.filter { it > 0 }.sortedDescending()
                println("$symbol $event: ${ids.size} stories in ${entries.size} entries $entries")
            }
            // Every merged entry and every split event, for reading by hand.
            for (e in events.filter { it.versions.size > 1 }) {
                val mixed = e.versions.map { byId.getValue(it.id).event }.distinct().size > 1
                detail.appendLine("GROUP $symbol ${if (mixed) "MIXED" else "ok"}")
                e.versions.forEach {
                    val l = byId.getValue(it.id)
                    detail.appendLine("  [${l.event}${if (l.other.isEmpty()) "" else "/" + l.other}] ${it.title}")
                }
            }
            events.flatMapIndexed { g, e -> e.versions.map { Triple(byId.getValue(it.id).event, g, it.title) } }
                .groupBy { it.first }
                .filterValues { v -> v.map { it.second }.distinct().size > 1 }
                .forEach { (event, v) ->
                    detail.appendLine("SPLIT $symbol $event")
                    v.sortedBy { it.second }.forEach { detail.appendLine("  g${it.second} ${it.third}") }
                }
        }
        figures.forEach { (name, f) -> println("$name: $f") }
        File(dir, if (only == null) "result.txt" else "result-$only.txt").writeText(figures.entries.joinToString("\n") { "${it.key}: ${it.value}" } + "\n\n" + detail)

        val strict = figures.getValue("ALL strict")
        assertTrue("Entries mixing two events: ${strict.mixed} of ${strict.merged}, over 1 in 50", strict.mixed * 50 <= strict.merged)
        assertTrue("Stories dropped as copies wrongly: ${strict.droppedWrongly}", strict.droppedWrongly == 0)
    }

    private fun read(c: List<String>, lexicon: SymbolLexicon) = NewsVersion(
        id = c[0],
        clusterId = c[1].ifEmpty { null },
        title = c[9],
        detail = c[10].ifEmpty { null },
        source = c[3],
        link = c[11],
        at = c[2].toLong(),
        category = Category.entries.firstOrNull { it.name == c[6] } ?: com.abhinavxt.newsforge.core.tag.Categorizer.categorize(c[9], null),
        tier = SourceTier.valueOf(c[5]),
        feedKind = FeedKind.entries.firstOrNull { it.name == c[4] } ?: FeedKind.RSS,
        named = lexicon.match(c[9]),
        tags = c[8].split(",").filter { it.isNotEmpty() },
        read = false,
        saved = false,
    )
}
