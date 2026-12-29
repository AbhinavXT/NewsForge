package com.abhinavxt.newsforge.sourcefix

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.sourcefix.old.OldCategorizer
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The one-time gate on unread stories. The real run needs `NEWS_SAMPLE_DIR` and `SOURCE_GATE=1`, is made
 * once, and writes `source-fix-evidence/gate-set-a-result.md`. `GATE_SET=b` reads `set-b-labels.tsv`.
 */
class SourceGateTest {

    @Test
    fun `the labelled check set against the limits`() {
        val dir = System.getenv("NEWS_SAMPLE_DIR")
        assumeTrue(dir != null && System.getenv("SOURCE_GATE") == "1")
        val set = System.getenv("GATE_SET")?.takeIf { it.isNotBlank() } ?: "a"
        val out = File(dir!!).absoluteFile.resolveSibling("source-fix-evidence").apply { mkdirs() }
        val result = File(out, "gate-set-$set-result.md")
        check(!result.exists()) { "Already run: $result. The set is checked once." }

        val pool = PoolStory.load(File(dir, "pool.tsv"), onlyOpenHalf = false).associateBy { it.id }
        val stories = Labelled.parse(File(dir, "set-$set-labels.tsv").readLines(), pool)
        val companies = File(dir, "tag-equity.csv").readText()
        val text = SourceGate.run(stories, OldRules(companies), NewRules(companies)).text(stories.size)
        result.writeText(text)
        println(text)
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

    @Test
    fun `every limit is counted on an invented set`() {
        val pool = rows.associate {
            it.id to PoolStory(it.id, "invented", it.kind, it.title, null, "Invented Times", it.stored, it.tier, NOON, "https://x.test/${it.id}")
        }
        val labels = listOf("id\tfeedKind\ttitle\tsummary\tstocks\tkinds\tholder_would_want\tnote") +
            rows.map { "${it.id}\t${it.kind}\t${it.title}\t${it.summary}\t${it.labels}\t" }
        val result = SourceGate.run(Labelled.parse(labels, pool), OldRules(companies), HeadlineKinds(companies))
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

    private companion object {
        /** Noon in India on a Tuesday. */
        const val NOON = 1_798_525_800_000L
    }
}
