package com.abhinavxt.newsforge.sourcefix

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.notify.WatchTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * What the new intake rules change for the reader, against the frozen old ones. The report itself needs
 * `NEWS_SAMPLE_DIR` (with `pool.tsv` and `tag-equity.csv`); it is written to `source-fix-evidence` beside it.
 * `FOLLOWED="SBIN:HOLDING,VEDL:WATCHING"` chooses the stocks; `POOL_HALF=ALL` reads the sealed half too.
 */
class SourceChangeReportTest {

    @Test
    fun `report what changes on the stored stories`() {
        val dir = System.getenv("NEWS_SAMPLE_DIR")
        assumeTrue(dir != null && File(dir, "pool.tsv").isFile && File(dir, "tag-equity.csv").isFile)
        val all = System.getenv("POOL_HALF") == "ALL"
        val rows = PoolStory.load(File(dir!!, "pool.tsv"), onlyOpenHalf = !all)
        val companies = File(dir, "tag-equity.csv").readText()
        val followed = System.getenv("FOLLOWED")?.takeIf { it.isNotBlank() }?.split(",")?.associate {
            val (symbol, tier) = it.trim().split(":")
            symbol.uppercase() to WatchTier.valueOf(tier.uppercase())
        }
        val out = File(dir).absoluteFile.resolveSibling("source-fix-evidence").apply { mkdirs() }
        val marks = File(out, "lost-marks.tsv").takeIf { it.isFile }?.readLines()
            ?.map { it.split("\t") }?.filter { it.size >= 3 }?.associate { (it[0] to it[1]) to it[2] }.orEmpty()

        val old = OldRules(companies)
        assertUnchanged(ChangeReport(rows, old, old, followed))

        val report = ChangeReport(rows, old, NewRules(companies), followed, marks)
        val suffix = if (all) "-all" else ""
        File(out, "source-change-full$suffix.md").writeText(report.full())
        File(out, "source-change-summary$suffix.md").writeText(report.summary())
        report.alerts.forEach { (name, a) -> println("$name: ${a.before} → ${a.after}, lost ${a.lost.size}, gained ${a.gained.size}") }
    }

    @Test
    fun `every stored story keeps the kind the old rules gave it`() {
        val dir = System.getenv("NEWS_SAMPLE_DIR")
        assumeTrue(dir != null && File(dir, "pool.tsv").isFile && File(dir, "tag-equity.csv").isFile)
        val rows = PoolStory.load(File(dir!!, "pool.tsv"), onlyOpenHalf = true)
        val companies = File(dir, "tag-equity.csv").readText()
        val old = OldRules(companies)
        val new = NewRules(companies)
        assertTrue(rows.isNotEmpty())
        val changed = rows.count { old.tag(it).category != new.tag(it).category }
        println("Kinds: ${rows.size} stories, $changed changed")
        assertEquals(0, changed)
    }

    private fun assertUnchanged(report: ChangeReport) {
        report.alerts.forEach { (name, a) ->
            assertEquals("$name lost", emptyList<AlertChange>(), a.lost)
            assertEquals("$name gained", emptyList<AlertChange>(), a.gained)
            assertEquals(name, a.before, a.after)
        }
        assertEquals(emptyList<String>(), report.scores.filter { it.before != it.after }.map { it.symbol })
    }

    private fun story(id: String, title: String, summary: String? = null, at: Long = NOON, kind: FeedKind = FeedKind.RSS, stored: Category = Category.OTHER) =
        PoolStory(id, "invented", kind, title, summary, "Invented Times", stored, SourceTier.WIRE, at, "https://x.test/$id")

    private val companies = "SYMBOL,NAME OF COMPANY, SERIES\nRETAIL,JHS Svendgaard Retail Ventures Limited,EQ\n"

    private val invented = listOf(
        story("01", "Retail investors pile into Cipla as it bags Rs 500 crore order"),
        story("02", "Infosys wins $2 billion contract from a European bank", at = NOON + HOUR),
        story("03", "Zomato announces merger with a logistics firm", at = NOON + 2 * HOUR),
        story("04", "Sensex ends higher as markets rally", "Cipla and Infosys led. SEBI issued a penalty order.", at = NOON + 3 * HOUR),
    )

    @Test
    fun `the old rules against themselves change nothing`() {
        val old = OldRules(companies)
        val report = ChangeReport(invented, old, old, null)
        assertUnchanged(report)
        assertTrue(report.alerts.getValue("Holding").before > 0)
    }

    @Test
    fun `a word taken for a company and a summary kind are reported lost`() {
        val followed = mapOf("RETAIL" to WatchTier.HOLDING, "CIPLA" to WatchTier.HOLDING)
        val report = ChangeReport(invented, OldRules(companies), NewRules(companies), followed)
        val lost = report.alerts.getValue("As followed").lost
        val word = lost.single { it.stock == "RETAIL" }
        assertEquals("word or namesake, not this company", word.reason)
        assertEquals("summary only", lost.single { it.stock == "CIPLA" && it.old.row.id == "04" }.reason)
        // Still rung for Cipla itself.
        assertTrue(lost.none { it.stock == "CIPLA" && it.old.row.id == "01" })
        assertTrue(report.summary().contains("Merge, change, or stop?"))
        assertTrue(report.full().contains("RETAIL"))
    }

    @Test
    fun `the total follows the news part by its share`() {
        assertEquals(50, SourceChange.total(null, 50))
        assertEquals(50, SourceChange.total(50, 50))
        assertEquals(54, SourceChange.total(100, 50))
    }

    @Test
    fun `the sealed half is left unread`() {
        val file = File.createTempFile("pool", ".tsv").apply { deleteOnExit() }
        file.writeText(
            listOf("1a", "7f", "8a", "f0").joinToString("\n") {
                listOf(it, it, "invented", "RSS", "Title", "", "Invented Times", "OTHER", "WIRE", "$NOON", "$NOON", "", "").joinToString("\t")
            },
        )
        assertEquals(listOf("1a", "7f"), PoolStory.load(file, onlyOpenHalf = true).map { it.id })
        assertEquals(4, PoolStory.load(file, onlyOpenHalf = false).size)
    }

    private companion object {
        const val HOUR = 3_600_000L

        /** Noon in India on a Tuesday: the market open, no quiet hours. */
        const val NOON = 1_798_525_800_000L
    }
}
