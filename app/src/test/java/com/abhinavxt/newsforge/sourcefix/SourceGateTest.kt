package com.abhinavxt.newsforge.sourcefix

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.sourcefix.old.OldCategorizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The one-time gate on unread stories. The real run needs `NEWS_SAMPLE_DIR`, `SOURCE_GATE=1` and the set's
 * name, `GATE_SET=b`, which reads `set-b-labels.tsv`. Each set is run once: its result file is claimed before
 * the count starts. Only counts are written and printed, so that the set stays unread.
 *
 * Sets a and c have been read. They alone may be run again, with `GATE_RERUN=<label>`, which lists the
 * stories too and writes `rerun-<label>-set-a.md` instead.
 */
class SourceGateTest {

    @Test
    fun `the labelled check set against the limits`() {
        val dir = System.getenv("NEWS_SAMPLE_DIR")
        assumeTrue(dir != null && System.getenv("SOURCE_GATE") == "1")
        val set = requireNotNull(System.getenv("GATE_SET")?.takeIf { it.isNotBlank() }) { "GATE_SET names the set" }
        println(gate(File(dir!!).absoluteFile, set, System.getenv("GATE_RERUN")?.takeIf { it.isNotBlank() }))
    }

    private fun gate(dir: File, set: String, rerun: String?): String {
        val out = dir.resolveSibling("source-fix-evidence").apply { mkdirs() }
        val labels = listOf(File(dir, "set-$set-labels.tsv"), File(out, "round2/set-$set-labels.tsv")).firstOrNull { it.isFile }
        checkNotNull(labels) { "No labels for set $set" }
        val lines = labels.readLines()
        val pool = PoolStory.load(File(dir, "pool.tsv"), lines.drop(1).map { it.substringBefore('\t') }.toSet()).associateBy { it.id }
        val stories = Labelled.parse(lines, pool)
        val companies = File(dir, "tag-equity.csv").readText()
        val result = if (rerun == null) {
            File(out, "gate-set-$set-result.md").also { check(it.createNewFile()) { "Already run: $it. The set is checked once." } }
        } else {
            check(set in READ) { "Set $set is checked once" }
            File(out, "rerun-$rerun-set-$set.md")
        }
        val gate = SourceGate.run(stories, OldRules(companies), NewRules(companies))
        result.writeText(gate.text(stories.size, totalsOnly = rerun == null))
        return gate.text(stories.size, totalsOnly = true)
    }

    private val companies = "SYMBOL,NAME OF COMPANY, SERIES\nRETAIL,JHS Svendgaard Retail Ventures Limited,EQ\n"

    private class Row(val id: String, val title: String, val labels: String, val summary: String = "-", val kind: FeedKind = FeedKind.RSS, val stored: Category = Category.OTHER, val tier: SourceTier = SourceTier.WIRE)

    /** Rules that take a kind from the headline alone, so that the invented set has kinds and alerts to lose. */
    private class HeadlineKinds(csv: String, private val rules: NewRules = NewRules(csv)) : IntakeRules by rules {
        override fun tag(s: PoolStory) = rules.tag(s).copy(category = s.filingKind ?: OldCategorizer.categorize(s.title, null))
    }

    /** Labels: stocks, kinds, wanted. */
    private val rows = listOf(
        // RETAIL is a word here: a wrong tag under the old rules.
        Row("01", "Retail investors pile into Cipla as it bags Rs 500 crore order", "CIPLA=S\tORDER_WIN\tyes"),
        // Two names a wrap only mentions; the old kind comes from the summary.
        Row("02", "Sensex ends higher as markets rally", "CIPLA=M,INFY=M\tOTHER\tno", "Cipla and Infosys led. SEBI issued a penalty order."),
        // A true subject the headline gives no sign of: lost, not named.
        Row("03", "Sensex, Nifty close flat", "CIPLA=S\tOTHER\tno", "Cipla sank 9% after a US FDA warning letter."),
        // Named in the headline and labelled a subject, but only the broker to the new rules.
        Row("04", "SBI Securities recommends buy on Cipla", "SBIN=C,CIPLA=S\tRATING,OTHER\tno"),
        // Unclear tags are left out of the count.
        Row("05", "Infosys shares in focus today", "INFY=U\tOTHER\t-"),
        // A filing, rung before and after.
        Row("06", "INFY — Bagging of orders", "INFY=S\tORDER_WIN\tyes", "Infosys has informed the exchange about an order.", FeedKind.NSE_ANNOUNCEMENT, Category.ORDER_WIN),
        // Kind from the summary only, rightly: becomes General, and both its alerts go.
        Row("07", "Big change for Cipla from Monday", "CIPLA=S\tREGULATORY\tyes", "SEBI has issued a penalty order."),
        // The old seed symbol, met under the new one.
        Row("08", "Zomato announces merger with a logistics firm", "ETERNAL=S\tMERGER\tyes"),
        // The old Tata Motors tag stands for the commercial company here.
        Row("09", "Tata Motors truck sales rise in December", "TMCV=S\tOTHER\tno"),
        // A kind nobody could tell.
        Row("10", "Cipla and the road ahead", "CIPLA=S\t?\t-"),
        // The same loss with no stock to follow: a market-wide alert.
        Row("11", "Big change for brokers from Monday", "CIPLA=M\tREGULATORY\tyes", "SEBI has issued a penalty order to Cipla.", tier = SourceTier.OFFICIAL),
    )

    private fun labels(rows: List<Row>) = listOf("id\tfeedKind\ttitle\tsummary\tstocks\tkinds\tholder_would_want\tnote") +
        rows.map { "${it.id}\t${it.kind}\t${it.title}\t${it.summary}\t${it.labels}\t" }

    private fun run(rows: List<Row>): GateResult {
        val pool = rows.associate {
            it.id to PoolStory(it.id, "invented", it.kind, it.title, null, "Invented Times", it.stored, it.tier, NOON, "https://x.test/${it.id}")
        }
        return SourceGate.run(Labelled.parse(labels(rows), pool), OldRules(companies), HeadlineKinds(companies))
    }

    @Test
    fun `every limit is counted on an invented set`() {
        val result = run(rows)
        val text = result.text(rows.size)
        val figures = result.limits.map { Triple(it.old, it.new, it.pass) }

        assertEquals(text, Triple("4 of 13 (30.8%)", "0 of 7 (0.0%)", true), figures[0])
        assertEquals(text, true, figures[1].third)
        assertEquals(text, Triple("had 9", "lost 2 of 9 (22.2%)", false), figures[2])
        assertEquals(text, Triple("had 9", "lost 1", false), figures[3])
        assertEquals(text, Triple("1 of 10 (10.0%)", "2 of 10 (20.0%)", false), figures[4])
        assertEquals(text, Triple("1 of 10 (10.0%)", "0 of 10 (0.0%)", true), figures[5])
        assertEquals(text, Triple("right 5", "2 of 5 (40.0%)", false), figures[6])
        assertEquals(text, Triple("rang 3", "lost 1 of 3 (33.3%)", false), figures[7])
        assertEquals(text, Triple("rang 1", "lost 0", true), figures[8])
        assertEquals(text, Triple("rang 1", "lost 1", true), figures[9])
    }

    @Test
    fun `an incident at a held stock still counts as rung`() {
        val title = "Infosys hit by cyberattack, services suspended"
        val pool = mapOf(
            "01" to PoolStory("01", "invented", FeedKind.RSS, title, "SEBI sought a report.", "Invented Times", Category.OTHER, SourceTier.WIRE, NOON, "https://x.test/01"),
        )
        val labels = listOf("header", "01\tRSS\t$title\tSEBI issued a penalty order.\tINFY=S\tOTHER\tyes\t")
        val holding = SourceGate.run(Labelled.parse(labels, pool), OldRules(companies), HeadlineKinds(companies)).limits[7]
        assertEquals("rang 1", holding.old)
        assertEquals("lost 0 of 1 (0.0%)", holding.new)
    }

    @Test
    fun `alerts nobody wanted and losses at Watching are counted`() {
        val stories = listOf(
            // Rang for a word under the old rules and for Cipla under both.
            Row("01", "Retail investors pile into Cipla as it bags Rs 500 crore order", "CIPLA=S\tORDER_WIN\tyes"),
            // Known noise, rung before and silent now.
            Row("02", "Infosys (NSE:INFY) - Stock Analysis", "INFY=S\tOTHER\tno", "Infosys results are due. Q3 net profit rises."),
            // Wanted, and its kind lost with the summary.
            Row("03", "Big change for Cipla from Monday", "CIPLA=S\tREGULATORY\tyes", "SEBI has issued a penalty order."),
            // Unwanted, and rung by both.
            Row("04", "Wipro bags Rs 500 crore order", "WIPRO=S\tORDER_WIN\tno"),
        )
        val result = run(stories)
        val text = result.text(stories.size)
        assertEquals(
            text,
            listOf("3" to "1", "2" to "1", "rang 2" to "lost 1 of 2 (50.0%)", "3" to "1", "2" to "1"),
            result.figures.map { it.old to it.new },
        )
    }

    @Test
    fun `totals show no story, id or stock`() {
        val counted = run(rows)
        assertTrue(counted.failing.isNotEmpty())
        val result = GateResult(counted.limits, counted.figures, counted.failing, found = listOf("01 CIPLA: ${rows[0].title}"))
        val text = result.text(rows.size, totalsOnly = true)
        // Every line is a count under a fixed name.
        assertEquals(1 + 2 + result.limits.size + result.figures.size + 1, text.trim().lines().size)
        val stocks = rows.flatMap { it.labels.substringBefore('\t').split(",") }.map { it.substringBefore('=') }
        for (word in rows.map { it.title } + stocks) assertFalse(word, word in text)
        assertFalse(text, Regex("(?m)^(?:- )?\\d\\d\\b(?! stories)").containsMatchIn(text))
        // The full text does show them.
        assertTrue(result.text(rows.size).contains(rows[2].title))
    }

    @Test
    fun `a set is checked once, and only a read one again`() {
        val home = File.createTempFile("gate", "").apply { delete(); mkdirs() }
        try {
            val dir = File(home, "news-sample").apply { mkdirs() }
            val out = File(home, "source-fix-evidence")
            File(dir, "tag-equity.csv").writeText(companies)
            File(dir, "pool.tsv").writeText(
                rows.joinToString("\n") {
                    listOf(it.id, it.id, "invented", it.kind, it.title, "", "Invented Times", it.stored, it.tier, NOON, NOON, "", "https://x.test/${it.id}").joinToString("\t")
                } + "\nff\tnot of the set",
            )
            for (set in listOf("a", "b")) File(dir, "set-$set-labels.tsv").writeText(labels(rows).joinToString("\n"))

            val first = gate(dir, "b", rerun = null)
            assertEquals(first, File(out, "gate-set-b-result.md").readText())
            assertEquals(run(rows).limits.map { it.old }, first.lines().drop(3).take(10).map { it.split(" | ")[1] })
            assertThrows(IllegalStateException::class.java) { gate(dir, "b", rerun = null) }
            assertThrows(IllegalStateException::class.java) { gate(dir, "b", rerun = "again") }
            // One set's run does not use up another's.
            gate(dir, "a", rerun = null)
            val kept = File(out, "gate-set-a-result.md").readText()
            gate(dir, "a", rerun = "fixed")
            assertEquals(kept, File(out, "gate-set-a-result.md").readText())
            assertTrue(File(out, "rerun-fixed-set-a.md").readText().contains("## true subjects lost"))
        } finally {
            home.deleteRecursively()
        }
    }

    private companion object {
        /** Sets that have been read, whose stories may be shown. */
        val READ = setOf("a", "c")

        /** Noon in India on a Tuesday. */
        const val NOON = 1_798_525_800_000L
    }
}
