package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.auto.AutoSettings
import com.abhinavxt.newsforge.core.auto.AutoState
import com.abhinavxt.newsforge.core.backup.FollowedBackup
import com.abhinavxt.newsforge.core.backup.FollowedRecord
import com.abhinavxt.newsforge.core.backup.MuteBackup
import com.abhinavxt.newsforge.core.backup.MuteRecord
import com.abhinavxt.newsforge.core.home.HomeLayout
import com.abhinavxt.newsforge.core.home.HomePin
import com.abhinavxt.newsforge.core.home.HomePins
import com.abhinavxt.newsforge.core.notify.AlertLog
import com.abhinavxt.newsforge.core.plan.Journal
import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.portfolio.Portfolio
import com.abhinavxt.newsforge.core.quote.IvDay
import com.abhinavxt.newsforge.core.quote.IvHistory
import com.abhinavxt.newsforge.core.research.ForecastDraft
import com.abhinavxt.newsforge.core.research.Holding
import com.abhinavxt.newsforge.core.research.Holdings
import com.abhinavxt.newsforge.core.research.NoteDraft
import com.abhinavxt.newsforge.core.research.ResearchChanges
import com.abhinavxt.newsforge.core.research.ResearchNote
import com.abhinavxt.newsforge.core.research.ResearchNotes
import com.abhinavxt.newsforge.core.research.ScoreLedger
import com.abhinavxt.newsforge.core.research.StrengthChanges
import com.abhinavxt.newsforge.core.scan.AlertState
import com.abhinavxt.newsforge.core.scan.IndicatorAlerts
import com.abhinavxt.newsforge.core.scan.SignalTracker
import com.abhinavxt.newsforge.core.strategy.Flip
import com.abhinavxt.newsforge.core.ta.ChartPoint
import com.abhinavxt.newsforge.core.ta.ChartDrawing
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** What the preference stores and backup files read after NSE renamed a share: old symbol alone, and both. */
class RenamedStoresTest {

    private fun prefs(vararg entries: Pair<String, Any?>) = FakePreferences(mutableMapOf(*entries))

    @Test
    fun namedListsHoldAShareOnce() {
        val line = JSONObject().put("i", "1").put("n", "Mine").put("s", JSONArray(listOf("ZOMATO", "TCS", "ETERNAL", "LTIM"))).toString()
        val lists = NamedLists(prefs("lists" to line))
        assertEquals(listOf("ETERNAL", "TCS", "LTM"), lists.lists.value.single().symbols)
    }

    @Test
    fun notesUnderBothNamesKeepBothTextsAndWhatDiffers() {
        val old = ResearchNote("ZOMATO", why = "old why", exitIf = "old exit", target = 200.0, condition = "close < 100")
        val new = ResearchNote("ETERNAL", why = "new why", target = 400.0, condition = "close < 300")
        val (notes, _) = ResearchNotes.decodeAll(listOf(ResearchNotes.encode(old), ResearchNotes.encode(new)))
        val one = notes.single()
        assertEquals("ETERNAL", one.symbol)
        assertEquals(400.0, one.target!!, 0.0)
        assertEquals("close < 300", one.condition)
        assertEquals("old exit", one.exitIf)
        listOf("new why", "old why", "200", "100").forEach { assertTrue(it, it in one.why) }
    }

    @Test
    fun aNoteUnderTheOldNameAloneMovesWithItsDraft() {
        val store = prefs(
            "notes" to ResearchNotes.encode(ResearchNote("LTIM", why = "w", condition = "close < 9")),
            "draft_LTIM" to ResearchNotes.encodeDraft(NoteDraft(why = "typed")),
        )
        val notes = ResearchNoteRepository(store, HoldingsRepository(prefs()))
        assertEquals("close < 9", notes.note("LTM").condition)
        assertEquals("typed", notes.draft("LTM")!!.why)
        assertEquals(setOf("LTM"), notes.drafts())
    }

    @Test
    fun draftsUnderBothNamesAreJoined() {
        val store = prefs(
            "draft_ZOMATO" to ResearchNotes.encodeDraft(NoteDraft(why = "old words")),
            "draft_ETERNAL" to ResearchNotes.encodeDraft(NoteDraft(why = "new words")),
        )
        val why = ResearchNoteRepository(store, HoldingsRepository(prefs())).draft("ETERNAL")!!.why
        assertTrue("old words" in why && "new words" in why)
    }

    @Test
    fun holdingsUnderBothNamesLoseNoWordsOrFigures() {
        val raw = Holdings.encode(listOf(Holding("ZOMATO", 10.0, 200.0, "old why", "old exit"), Holding("ETERNAL", 5.0, 250.0, "new why")))
        val one = HoldingsRepository(prefs("holdings" to raw)).holdings.value.single()
        assertEquals("ETERNAL", one.symbol)
        assertEquals(5.0, one.quantity!!, 0.0)
        assertEquals(250.0, one.averagePrice!!, 0.0)
        assertEquals("old exit", one.exitIf)
        listOf("new why", "old why", "quantity 10", "average 200").forEach { assertTrue(it, it in one.thesis) }
        val alone = Holdings.decode(Holdings.encode(listOf(Holding("TATAMOTORS", 3.0, 900.0)))).single()
        assertEquals(Holding("TMPV", 3.0, 900.0), alone)
    }

    @Test
    fun forecastsUnderBothNamesShowTheNewAndKeepTheOld() {
        val old = ForecastDraft("ZOMATO", growth = "10", at = 1)
        val new = ForecastDraft("ETERNAL", growth = "20", at = 2)
        val oldLine = old.encode()
        val store = prefs("forecasts" to "$oldLine\n${new.encode()}")
        val forecasts = ForecastRepository(store)
        assertEquals("20", forecasts.get("ETERNAL").growth)
        forecasts.set(forecasts.get("ETERNAL").copy(growth = "30"))
        assertEquals("30", forecasts.get("ETERNAL").growth)
        assertEquals(oldLine, store.getString("aside_ETERNAL", null))
    }

    @Test
    fun aForecastUnderTheOldNameIsReadAndReplaced() {
        val store = prefs("forecasts" to ForecastDraft("ZOMATO", growth = "10").encode())
        val forecasts = ForecastRepository(store)
        assertEquals("10", forecasts.get("ETERNAL").growth)
        forecasts.set(forecasts.get("ETERNAL").copy(growth = "11"))
        assertEquals(1, forecasts.export().lines().size)
        assertNull(store.getString("aside_ETERNAL", null))
    }

    @Test
    fun drawingsAreMergedUnderTheNewName() {
        fun level(price: Double) = ChartDrawing(ChartPoint(1, price))
        val store = prefs(
            "drawings:ZOMATO" to ChartDrawing.encode(listOf(level(10.0), level(20.0))),
            "drawings:ETERNAL" to ChartDrawing.encode(listOf(level(20.0))),
        )
        val charts = ChartPreferences(store)
        assertEquals(listOf(level(20.0), level(10.0)), charts.drawings("ETERNAL"))
        assertNull(store.getString("drawings:ZOMATO", null))
        charts.restoreDrawings("LTIM=" + ChartDrawing.encode(listOf(level(5.0))))
        assertEquals(listOf(level(5.0)), charts.drawings("LTM"))
    }

    @Test
    fun volatilityReadingsAreMergedUnderTheNewName() {
        fun day(of: Int, iv: Double) = IvDay(LocalDate.of(2026, 1, of), iv)
        val store = prefs(
            "ZOMATO" to IvHistory.encode(listOf(day(1, 10.0), day(2, 11.0))),
            "ETERNAL" to IvHistory.encode(listOf(day(2, 20.0))),
        )
        renameReadings(store)
        assertEquals(listOf(day(1, 10.0), day(2, 20.0)), IvHistory.decode(store.getString("ETERNAL", null)))
        assertNull(store.getString("ZOMATO", null))
    }

    @Test
    fun paperTradesJournalAndPortfolioKeepTheirNumbers() {
        val (_, trades) = PaperBook.decode("cash=100.0\n1|ZOMATO|L|7|201.5|||5||||\n2|ETERNAL|L|3|300.0|||6||||")
        assertEquals(listOf("ETERNAL" to 7, "ETERNAL" to 3), trades.map { it.symbol to it.quantity })
        assertEquals(201.5, trades.first().entry, 0.0)
        assertEquals("LTM", Journal.decode("1|LTIM|s|L|10|9|1|0|||note").single().symbol)
        val lots = Portfolio.decode("TATAMOTORS|2025-01-02|B|4.0|900.0\nTMPV|2025-02-02|B|1.0|400.0")
        assertEquals(listOf("TMPV" to 4.0, "TMPV" to 1.0), lots.map { it.symbol to it.quantity })
        val csv = "symbol,trade_date,trade_type,quantity,price\nZOMATO,2025-01-02,buy,4,200"
        assertEquals("ETERNAL", Portfolio.parseTradebook(csv).single().symbol)
    }

    @Test
    fun alertsScansAndScoresReadTheNewSymbol() {
        assertEquals("ETERNAL", IndicatorAlerts.decode("id\tZOMATO\tl\trsi < 30\ttrue\ttrue").single().symbol)
        val signals = SignalTracker.decode("ZOMATO|r|n|BULLISH|5|1.0\nETERNAL|r|n|BULLISH|5|2.0\nLTIM|r|n|BULLISH|5|3.0")
        assertEquals(listOf("ETERNAL" to 2.0, "LTM" to 3.0), signals.map { it.symbol to it.entry })
        val marks = ScoreLedger.decode("ZOMATO|2026-01-01|50|UNKNOWN|10\nETERNAL|2026-01-01|60|UNKNOWN|10\nZOMATO|2026-01-02|40|UNKNOWN|10")
        assertEquals(listOf("2026-01-01" to 60, "2026-01-02" to 40), marks.map { it.day to it.score })
        val kept = StrengthChanges.decode("ETERNAL|2026-01-01|60|UNKNOWN|||\nZOMATO|2026-01-01|50|UNKNOWN|||\nLTIM|2026-01-01|5|UNKNOWN|||")
        assertEquals(mapOf("ETERNAL" to 60, "LTM" to 5), kept.mapValues { it.value.score })
        assertEquals(mapOf("ETERNAL|k" to true, "LTM|k" to false), Flip.decode("ETERNAL|k\t1\nZOMATO|k\t0\nLTIM|k\t0"))
        val state = AlertState("f", LocalDate.of(2026, 1, 1), mapOf("ZOMATO" to LocalDate.of(2026, 1, 1)))
        assertEquals(setOf("ETERNAL"), AlertState.decode(state.encode())!!.out.keys)
        assertEquals(listOf("ETERNAL"), AlertLog.decode("""{"at":1,"k":"${com.abhinavxt.newsforge.core.notify.AlertType.entries.first().name}","s":["ZOMATO","ETERNAL"],"t":"x"}""")!!.symbols)
    }

    @Test
    fun researchMemoryOfTheNewNameWins() {
        fun line(symbol: String, at: Long) = """{"m":"$symbol","at":$at,"c":true,"s":0,"sp":0,"sv":0}"""
        val both = ResearchChanges.memories(listOf(line("ETERNAL", 2), line("ZOMATO", 9), line("LTIM", 4)))
        assertEquals(mapOf("ETERNAL" to 2L, "LTM" to 4L), both.mapValues { it.value.pageAtMillis })
        assertEquals("ETERNAL", ResearchChanges.change("""{"s":"ZOMATO","k":"RESULTS","t":"x","at":1}""")?.symbol ?: "ETERNAL")
    }

    @Test
    fun homePinsChartAndRecentStocksFollowTheRename() {
        val pins = HomePins.decode(JSONArray("""[{"stock":"ZOMATO"},{"stock":"ETERNAL"},{"stock":"LTIM"}]"""))
        assertEquals(listOf("ETERNAL", "LTM"), pins.map { (it as HomePin.Stock).symbol })
        val layout = HomeLayout.decode("""{"chart":"tatamotors"}""", emptyList(), emptyList())
        assertEquals("TMPV", layout.chartSymbol)
    }

    @Test
    fun anOldBackupFileGivesTheNewSymbols() {
        val followed = FollowedBackup.decode("ZOMATO\tLEVERAGED\t1\tALL\nETERNAL\tWATCHING\t2\tMUTED\nTATAMOTORS\tHOLDING\t3\t")
        assertEquals(
            listOf(FollowedRecord("ETERNAL", "LEVERAGED", 1, "MUTED"), FollowedRecord("TMPV", "HOLDING", 3, null)),
            followed.sortedBy { it.symbol },
        )
        assertEquals(
            listOf(MuteRecord("SYMBOL", "ETERNAL", 1), MuteRecord("KEYWORD", "zomato", 2)),
            MuteBackup.decode("SYMBOL\tzomato\t1\nKEYWORD\tzomato\t2"),
        )
        val lists = NamedLists(prefs())
        lists.restore(JSONObject().put("i", "1").put("n", "Old").put("s", JSONArray(listOf("LTIM"))).toString())
        assertEquals(listOf("LTM"), lists.lists.value.single().symbols)
        val holdings = HoldingsRepository(prefs())
        holdings.restore("ZOMATO|10|200|why|")
        val notes = ResearchNoteRepository(prefs(), holdings)
        notes.restore(ResearchNotes.encode(ResearchNote("LTIM", why = "old file")))
        assertEquals("old file", notes.note("LTM").why)
        assertEquals("why", notes.note("ETERNAL").why)
    }

    @Test
    fun theAutoTradersSavedStateStillReads() {
        val start = AutoState.start(AutoSettings(), listOf("ZOMATO", "ETERNAL", "TCS"))
        val trade = "trade=1|ZOMATO|L|7|201.5|||5||||"
        val written = start.encode().replace("trades=0", "trades=1").removeSuffix("end") + PaperBook.encode(1.0, PaperBook.decode(trade.removePrefix("trade=")).second)
            .lines()[1].replace("|ETERNAL|", "|ZOMATO|").let { "trade=$it\nend" }
        val read = AutoState.decode(written)!!
        assertEquals(listOf("ETERNAL", "TCS"), read.symbols)
        assertEquals("ETERNAL", read.trades.single().symbol)
        assertEquals(7, read.trades.single().quantity)
    }

    @Test
    fun aBackupWithForecastsUnderBothNamesBringsTheNew() {
        val forecasts = ForecastRepository(prefs())
        forecasts.restore(ForecastDraft("ZOMATO", growth = "1").encode() + "\n" + ForecastDraft("ETERNAL", growth = "2").encode())
        assertEquals("2", forecasts.get("ETERNAL").growth)
    }

    @Test
    fun splitAlertsAreRemembered() {
        val store = prefs()
        SplitAlerts(store).add(listOf(1, 2))
        SplitAlerts(store).add(listOf(2, 3))
        assertEquals(setOf(1L, 2L, 3L), SplitAlerts(store).ids())
    }
}
