package com.abhinavxt.newsforge.data

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.research.ForecastDraft
import com.abhinavxt.newsforge.core.research.Holding
import com.abhinavxt.newsforge.core.backup.FeedBackup
import com.abhinavxt.newsforge.data.net.BackupJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy

/** The reader's columns through the backup file's books, with every other book real and empty. */
class TradeBooksColumnsTest {

    @get:Rule val folder = TemporaryFolder()

    /** Only what the stores ask of a Context; made without its constructor, which the JVM has none of. */
    private class Phone : ContextWrapper(null) {
        lateinit var files: HashMap<String, FakePreferences>
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = files.getOrPut(name) { FakePreferences() }
    }

    private inner class App {
        private val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        private val phone = (unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, Phone::class.java) as Phone)
            .apply { files = HashMap() }
        val columns = ColumnChoices(phone)
        val holdings = HoldingsRepository(phone)
        private val noTrader = object : AutoStore {
            override fun read(): String? = null
            override fun write(text: String?) = Unit
            override fun setAside(text: String) = Unit
        }
        private val noSources = Proxy.newProxyInstance(AutoSources::class.java.classLoader, arrayOf(AutoSources::class.java)) { _, _, _ -> null } as AutoSources
        val forecasts = ForecastRepository(phone)
        val words = WordAlertRepository(FakePreferences(), folder.newFolder().resolve("word_matches"), { emptySet() })
        val investors = FollowedInvestors(FakePreferences())
        val lists = NamedLists(FakePreferences())
        val shortcuts = DeskShortcuts(FakePreferences())
        val books = TradeBooks(
            PaperRepository(phone), PaperRepository(phone, "scan"), PaperRepository(phone, "strategy"), TradingPreferences(phone),
            PortfolioRepository(phone), holdings, ChartPreferences(phone), AutoTraderRepository(noTrader, noSources, folder.root),
            ResearchNoteRepository(phone, holdings), columns, forecasts,
            words, investors, lists,
        ) { shortcutReads++; shortcuts }
        var shortcutReads = 0
    }

    @Test fun `words for filings travel in the backup`() {
        val old = App()
        old.words.add("buyback", true)
        val new = App()
        assertEquals(0, new.books.restore(old.books.export()))
        assertEquals(listOf("buyback"), new.words.alerts.value.map { it.phrase })
    }

    @Test fun `followed investors travel in the backup, which stays at version 2`() {
        val old = App()
        old.investors.follow("Mr Ramesh Damani")
        val file = BackupJson.encode(emptyList(), "2026-12-28T00:00:00Z", old.books.export())
        assertEquals(2, org.json.JSONObject(file).getInt(FeedBackup.VERSION_KEY))
        val new = App()
        assertEquals(0, new.books.restore(BackupJson.books(file)))
        assertEquals(listOf("Mr Ramesh Damani"), new.investors.names.value)
        assertEquals(1, new.books.followedCount)
        assertEquals(". Followed investors restored: 1", TradeBooks.restoredNote(0, 0, 0, 1))
    }

    @Test fun `named lists travel in the backup, the phone's list of the same name winning`() {
        val old = App()
        old.lists.add(old.lists.create("Banks")!!, "SBIN")
        old.lists.add(old.lists.create("Metals")!!, "VEDL")
        val file = BackupJson.encode(emptyList(), "2026-12-28T00:00:00Z", old.books.export())
        assertEquals(2, org.json.JSONObject(file).getInt(FeedBackup.VERSION_KEY))
        val new = App()
        new.lists.add(new.lists.create("banks")!!, "HDFCBANK")
        assertEquals(0, new.books.restore(BackupJson.books(file)))
        assertEquals(listOf("banks" to listOf("HDFCBANK"), "Metals" to listOf("VEDL")), new.lists.lists.value.map { it.name to it.symbols })
        assertEquals(2, new.books.listCount)
        assertEquals(". Lists restored: 1", TradeBooks.restoredNote(0, 0, lists = 1))
    }

    @Test fun `pinned commands travel in the backup, adding to the phone's`() {
        val old = App()
        old.shortcuts.update { it.copy(pins = listOf("portfolio", "news")) }
        val file = BackupJson.encode(emptyList(), "2026-12-29T00:00:00Z", old.books.export())
        val new = App()
        new.shortcuts.update { it.copy(pins = listOf("news", "help")) }
        assertEquals(0, new.books.restore(BackupJson.books(file)))
        assertEquals(listOf("news", "help", "portfolio"), new.shortcuts.state.value.pins)
        assertEquals(3, new.books.pinCount)
        assertEquals(". Pinned commands restored: 1", TradeBooks.restoredNote(0, 0, pins = 1))
        assertEquals(". Scheduled commands restored, and set to run: 2", TradeBooks.restoredNote(0, 0, schedules = 2))
    }

    @Test fun `a backup from before the pins restores and leaves them alone`() {
        val old = used().books.export() - "deskShortcuts"
        val phone = App().apply { shortcuts.update { it.copy(pins = listOf("help")) } }
        assertEquals(1, phone.books.restore(old))
        assertEquals(listOf("help"), phone.shortcuts.state.value.pins)
    }

    @Test fun `building the books does not read the pins`() {
        val phone = App()
        assertEquals(0, phone.shortcutReads)
        phone.books.export()
        assertEquals(1, phone.shortcutReads)
    }

    private fun used() = App().apply {
        columns.setColumns(listOf("pe", "roe"))
        columns.setTable(true)
        holdings.upsert(Holding("TCS", 1.0))
    }

    @Test fun `the columns travel in the backup`() {
        val old = used()
        val new = App()
        new.books.restoreChoices(old.books.export())
        assertEquals(old.columns.choices.value, new.columns.choices.value)
    }

    @Test fun `forecasts travel in the backup`() {
        val old = used().apply { forecasts.set(ForecastDraft("TCS", growth = "8")) }
        val new = App()
        new.books.restore(old.books.export())
        assertEquals("8", new.forecasts.get("TCS").growth)
    }

    @Test fun `a backup from before the columns leaves them alone`() {
        val old = used().books.export() - "columns"
        val phone = App().apply { columns.setColumns(listOf("pb")) }
        phone.books.restore(old)
        assertEquals(0, phone.books.restoreChoices(old))
        assertEquals(listOf("pb"), phone.columns.choices.value.columns)
        assertFalse(phone.columns.choices.value.table)
        // A later backup still adds what this phone has not chosen.
        phone.books.restoreChoices(used().books.export())
        assertTrue(phone.columns.choices.value.table)
        assertEquals(listOf("TCS"), phone.holdings.holdings.value.map { it.symbol })
    }

    @Test fun `a name an app does not know is passed over and the rest restored`() {
        // What an app without columns does with "columns", shown with a name this one does not have.
        val books = used().books.export()
        val phone = App()
        val newer = books - "columns" + ("fromANewerApp" to books.getValue("columns"))
        assertTrue(phone.books.restore(newer) > 0)
        assertEquals(0, phone.books.restoreChoices(newer))
        assertEquals(ColumnChoices.DEFAULT_COLUMNS, phone.columns.choices.value.columns)
        assertEquals(listOf("TCS"), phone.holdings.holdings.value.map { it.symbol })
        assertEquals(2, phone.books.restoreChoices(books))
        assertEquals(listOf("pe", "roe"), phone.columns.choices.value.columns)
    }

    @Test fun `restored choices are not counted as rows, and are named`() {
        val books = used().books.export()
        val phone = App()
        assertEquals(1, phone.books.restore(books))
        assertEquals(2, phone.books.restoreChoices(books))
        assertEquals(". 1 trades, holdings, notes, forecasts and chart lines added. Table columns and figures restored", TradeBooks.restoredNote(1, 2))
        assertEquals(". Table columns and figures restored", TradeBooks.restoredNote(0, 1))
        assertEquals("", TradeBooks.restoredNote(0, 0))
        assertEquals(". Words for filings restored: 2", TradeBooks.restoredNote(0, 0, 2))
    }

    @Test fun `the phone's own choice wins a restore`() {
        val phone = App().apply { columns.setColumns(listOf("pb")) }
        phone.books.restoreChoices(used().books.export())
        assertEquals(listOf("pb"), phone.columns.choices.value.columns)
        assertTrue(phone.columns.choices.value.table)
    }
}
