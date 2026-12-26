package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.desk.ScanAnswers
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.ScreenerParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SectorScanTest {

    private fun query(text: String) = (Formula.parse(text) as Formula.Parsed.Ok).query
    private fun refusal(text: String) = (Formula.parse(text) as Formula.Parsed.Error).message

    private fun page(symbol: String, file: String) =
        ScreenerParser.parse(symbol, javaClass.getResource("/research/$file")!!.readText(), 0L)!!

    private val sbin = page("SBIN", "screener-sbin.html")
    private val tcs = page("TCS", "screener-tcs.html")
    private val bare = tcs.copy(symbol = "BARE", broadIndustry = null, industry = null)

    private val now = 100 * DAY
    private val bars = (0..9).map { Candle(now - (9 - it) * DAY, 100.0, 101.0, 99.0, 100.0, 1.0) }

    private fun input(page: Fundamentals?) =
        ScanInput(bars, DatedFacts(emptyMap(), emptyMap(), data = StockData(page)), nowMillis = now)

    private fun judge(text: String, page: Fundamentals?) = Formula.judge(query(text), input(page), bars.lastIndex)

    private fun rule(text: String) = ScanRule("custom:1", "Mine", emptyList(), custom = true, formula = query(text))

    @Test
    fun namesAreThoseOfTheCompanyPages() {
        assertEquals(true, judge("sector(banks)", sbin))
        assertEquals(true, judge("SECTOR(  BANKS )", sbin))
        assertEquals(true, judge("industry(Public  Sector Bank)", sbin))
        assertEquals(false, judge("sector(banks)", tcs))
        assertEquals(true, judge("sector(it - software) and industry(computers - software & consulting)", tcs))
        assertEquals(true, judge("sector(power; banks)", sbin))
        assertEquals(true, judge("not sector(banks)", tcs))
        assertEquals(true, judge("sector(banks) or close > 1", tcs))
        assertEquals(false, judge("sector(banks) and close > 1", tcs))
    }

    @Test
    fun aStockWithNoPageOrNoSectorIsUnknownAlsoUnderNot() {
        for (page in listOf(null, bare)) {
            assertNull(judge("sector(banks)", page))
            assertNull(judge("not sector(banks)", page))
            assertNull(judge("not (sector(banks) and close > 1)", page))
            assertEquals(true, judge("sector(banks) or close > 1", page))
        }
    }

    @Test
    fun itIsACompanyFigureToTheRestOfTheApp() {
        val alone = rule("sector(banks)")
        assertTrue(alone.needsAccounts && alone.accountsOnly && alone.onlyToday && alone.noStreak && alone.neverRings)
        val priced = rule("sector(banks) and close > 1")
        assertTrue(priced.needsAccounts && !priced.accountsOnly && priced.onlyToday && !priced.neverRings && !priced.wantsLatest)
        assertTrue(refusal("within(3, sector(banks))").contains("today only"))
        assertTrue(refusal("streak(sector(banks)) > 1").contains("today only"))
    }

    @Test
    fun itIsNotAValue() {
        for (text in listOf("sector(banks) > 1", "close > 1 sort by industry(x)", "avg(sector(banks), 3) > 1")) {
            assertTrue(text, refusal(text).contains("not a value"))
        }
        assertTrue(refusal("sector()").contains("needs a name"))
        assertTrue(refusal("sector(a | b)").contains(";"))
    }

    @Test
    fun hardNamesPrintAndReadBackAtAnyDepth() {
        val words = listOf("oil", "and", "or", "not", "&", "-", "/", ",", "3", "(bpo)", "within", "top", "sort", "it", "1,000", ">")
        val random = java.util.Random(5)
        fun name() = List(1 + random.nextInt(5)) { words[random.nextInt(words.size)] }.joinToString(" ").takeUnless { "sort by" in it } ?: "banks"
        fun tree(depth: Int): Formula.Node {
            if (depth == 0 || random.nextInt(3) == 0) {
                return if (random.nextInt(4) == 0) query("close > 1").root
                else Formula.Node.Member(random.nextBoolean(), List(1 + random.nextInt(3)) { name() }.distinct())
            }
            fun parts() = List(2) { tree(depth - 1) }
            return when (random.nextInt(3)) {
                0 -> Formula.Node.Not(tree(depth - 1))
                1 -> Formula.Node.All(parts())
                else -> Formula.Node.Either(parts())
            }
        }
        repeat(3000) {
            val typed = Formula.format(Formula.Query(tree(4)))
            val read = query(typed)
            // Brackets that change nothing are not kept, so it is the written form that must hold still.
            assertEquals(typed, Formula.format(read), Formula.format(query(Formula.format(read))))
            assertEquals(typed, read.root, query(Formula.format(read)).root)
            val draft = ScanDraft.of(typed)
            assertNotNull(typed, draft.rows)
            assertEquals(typed, draft.rows, ScanDraft.restore(draft.encode()).rows)
        }
    }

    @Test
    fun tappingAddsChangesTurnsAndRemoves() {
        fun ScanDraft.Edit.done() = (this as ScanDraft.Edit.Done).draft
        var draft = ScanDraft.of("pb < 1.5")
        draft = MemberEdit(false).toggle("Banks").apply(draft).done()
        assertEquals("pb < 1.5 and sector(banks)", draft.text)
        val row = draft.rows!![1] as ScanDraft.Member
        val changed = MemberEdit.restore(MemberEdit.of(row).toggle("Power").copy(not = true).save())
        draft = changed.apply(draft).done()
        assertEquals("pb < 1.5 and not sector(banks; power)", draft.text)
        val cased = GroupNames(mapOf("Banks" to 1, "Power" to 1))
        assertEquals("Sector is not Banks or Power", draft.sentence(draft.rows!![1], cased::cased, ScanValues::name))
        assertEquals("pb < 1.5", draft.remove(draft.rows!![1].id).done().text)
        val grouped = MemberEdit(true, newGroup = true).toggle("Public Sector Bank").apply(draft).done()
        assertEquals("pb < 1.5 and not sector(banks; power) and industry(public sector bank)", grouped.text)
        val group = grouped.rows!!.last() as ScanDraft.Group
        val more = MemberEdit(false, group = group.id).toggle("banks").apply(grouped).done()
        assertEquals("pb < 1.5 and not sector(banks; power) and (industry(public sector bank) or sector(banks))", more.text)
        assertEquals(more.rows, ScanDraft.restore(more.encode()).rows)
    }

    @Test
    fun aSavedScanIsStoredWhole() {
        val saved = rule("sector(oil, gas & fuels; banks) and pb < 1.5")
        assertEquals(saved.formula, ScanEngine.decodeCustom(ScanEngine.encodeCustom(listOf(saved))).single().formula)
    }

    @Test
    fun theNotesSayWhatCouldNotBeChecked() {
        val rule = rule("not sector(bankz) and pb < 100")
        fun known(page: Fundamentals) = DatedFacts(mapOf(Formula.Fact.PB to 1.0), emptyMap(), data = StockData(page))
        val results = ScanResults.of(
            setOf("SBIN", "BARE"), mapOf("SBIN" to bars, "BARE" to bars), emptyMap(), listOf(rule),
            mapOf("SBIN" to known(sbin), "BARE" to known(bare)), now,
        )
        assertEquals(listOf("SBIN"), results.hits.getValue(rule.id).map { it.symbol })
        assertEquals(1, results.judged(listOf(rule)))
        val name = "No company on this phone is in the sector “bankz”. Nearest: Banks."
        val note = results.checkedNote(rule)!!
        assertTrue(note, note.startsWith(name) && "1 could not be checked: the company page gives no sector." in note)
        assertFalse(note, "so far" in note)
        assertTrue(results.copy(hits = emptyMap()).emptyNote(rule).startsWith(name))
        assertNull(GroupNames().note(rule.formula))
    }

    private fun over(text: String) = rule(text).let { rule ->
        val known = mapOf("SBIN" to DatedFacts(emptyMap(), emptyMap(), data = StockData(sbin)), "TCS" to DatedFacts(mapOf(Formula.Fact.PB to 1.0), emptyMap(), data = StockData(tcs)))
        rule to ScanResults.of(known.keys, known.keys.associateWith { bars }, emptyMap(), listOf(rule), known, now)
    }

    @Test
    fun theDeskSaysWhatTheScansPageSays() {
        for (text in listOf("sector(banking)", "not sector(banking)")) {
            val (rule, results) = over(text)
            val page = results.checkedNote(rule).orEmpty() + if (results.hits[rule.id].isNullOrEmpty()) results.emptyNote(rule) else ""
            val desk = ScanAnswers.scan("it", listOf(rule), results).text
            val said = "No company on this phone is in the sector “banking”. Nearest: Banks"
            assertTrue(page, said in page)
            assertTrue(desk, said in desk)
        }
        val dated = rule("resultsin <= 7")
        val results = ScanResults.of(setOf("A"), mapOf("A" to bars), emptyMap(), listOf(dated), emptyMap(), now)
        assertTrue("no results date announced" in ScanAnswers.scan("it", listOf(dated), results).text)
    }

    @Test
    fun aWiderGroupsNameGetsAHint() {
        val (rule, results) = over("sector(financial services)")
        assertTrue(results.emptyNote(rule), "A wider group, such as Financial Services, is not on the company pages" in results.emptyNote(rule))
        val (narrow, named) = over("sector(public sector bank)")
        assertTrue(named.emptyNote(narrow), "industry(public sector bank)" in named.emptyNote(narrow))
    }

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
    }
}
