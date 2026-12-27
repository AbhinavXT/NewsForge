package com.abhinavxt.newsforge.work

import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.ResearchNotes
import com.abhinavxt.newsforge.data.FactsRepository
import com.abhinavxt.newsforge.data.FakePreferences
import com.abhinavxt.newsforge.data.HoldingsRepository
import com.abhinavxt.newsforge.data.MarketDataRepository
import com.abhinavxt.newsforge.data.ResearchNoteRepository
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.data.ScanAlertStore
import com.abhinavxt.newsforge.data.ScanPreferences
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.util.zip.GZIPOutputStream

class NoteCheckTest {

    @get:Rule val folder = TemporaryFolder()

    // March 2026: the 10th is a Tuesday.
    private fun millis(day: Int, hour: Int) = LocalDate.of(2026, 3, day).atTime(hour, 0).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
    private fun epoch(day: Int) = LocalDate.of(2026, 3, day).toEpochDay()

    private var now = millis(10, 19)
    private val closes = HashMap<Int, Double>()
    private var requests = 0
    private val rang = ArrayList<String>()
    private var mayRing = true
    private var full = false
    private val disk = object : SharedPreferences {
        private val inner = FakePreferences()
        override fun edit(): SharedPreferences.Editor {
            val editor = inner.edit()
            return object : SharedPreferences.Editor by editor {
                override fun putString(key: String, value: String?) = apply { editor.putString(key, value) }
                override fun putInt(key: String, value: Int) = apply { editor.putInt(key, value) }
                override fun commit() = !full && editor.commit()
            }
        }
        override fun getString(key: String, defValue: String?) = inner.getString(key, defValue)
        override fun getInt(key: String, defValue: Int) = inner.getInt(key, defValue)
        override fun getAll() = inner.all
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = inner.getStringSet(key, defValues)
        override fun getLong(key: String, defValue: Long) = inner.getLong(key, defValue)
        override fun getFloat(key: String, defValue: Float) = inner.getFloat(key, defValue)
        override fun getBoolean(key: String, defValue: Boolean) = inner.getBoolean(key, defValue)
        override fun contains(key: String) = inner.contains(key)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    }

    private fun notes() = ResearchNoteRepository(disk, HoldingsRepository(FakePreferences()))

    /** A new one each time, as a new process has; every request it could make is counted. */
    private fun steps(notes: ResearchNoteRepository = notes()): NoteCheckSteps {
        val fetcher = FeedFetcher(
            OkHttpClient.Builder().addInterceptor { chain ->
                requests++
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body("".toResponseBody("text/html".toMediaType())).build()
            }.build(),
        )
        // Only search reads it, and it needs a Context that the JVM has none of.
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val directory = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, SymbolDirectory::class.java) as SymbolDirectory
        val research = ResearchRepository(fetcher, directory, folder.root) { now }
        return NoteCheckSteps(
            notes = notes,
            stored = { symbols -> symbols.associateWith { closes.toSortedMap().map { (d, c) -> Candle(millis(d, 9), c, c, c, c, 1.0) } } },
            files = null,
            events = { null },
            facts = FactsRepository(research, MarketDataRepository(fetcher, ScanPreferences(FakePreferences(), ScanAlertStore(File(folder.root, "alerts")))) { now }) { now },
            research = research,
            mayRing = { mayRing },
            notify = { _, title, text -> rang.add("$title | $text") },
            clock = { now },
        )
    }

    private fun check(atSave: Boolean = false) = runBlocking { checkNotes(steps(), atSave = atSave) }

    private fun watch(condition: String) = assertTrue(notes().save("TCS", "", "it breaks", null, condition))

    private fun note() = notes().note("TCS")

    private fun page(at: Long) = File(folder.root, "screener/TCS.html.gz").apply {
        parentFile!!.mkdirs()
        GZIPOutputStream(outputStream()).use { it.write(requireNotNull(NoteCheckTest::class.java.getResourceAsStream("/research/screener-tcs.html")).readBytes()) }
        setLastModified(at)
    }

    @Test
    fun itRingsOnceAcrossSyncsAndARestart() {
        closes[9] = 510.0
        closes[10] = 510.0
        watch("close < 500")
        check()
        assertEquals(epoch(10), note().checked)
        closes[11] = 495.0
        now = millis(11, 19)
        check()
        check()
        closes[12] = 480.0
        now = millis(12, 19)
        check()
        assertEquals(listOf("TCS: what you were watching for happened | Price closes below ₹500.00, on the close of 11 Mar 2026.\nWhat would prove you wrong: it breaks"), rang)
        assertEquals(epoch(11), note().happened)
    }

    @Test
    fun alreadyTrueWhenSavedDoesNotRing() {
        closes[10] = 450.0
        watch("close < 500")
        check(atSave = true)
        check()
        assertTrue(note().atSave)
        assertTrue(rang.isEmpty())
    }

    @Test
    fun whatCannotBeToldNowIsToldLater() {
        closes[10] = 450.0
        watch("close < 500")
        mayRing = false
        check()
        assertEquals(epoch(10), note().happened)
        assertTrue(rang.isEmpty())
        mayRing = true
        check()
        check()
        assertEquals(1, rang.size)
    }

    @Test
    fun withoutTheDaysCloseItSaysSoAndTriesAgain() {
        closes[9] = 450.0
        watch("close < 500")
        check()
        assertNull(note().happened)
        assertEquals("no closing price for 10 Mar 2026 on this phone yet", note().cannot)
        assertTrue(rang.isEmpty())
        closes[10] = 450.0
        check()
        assertEquals(1, rang.size)
    }

    @Test
    fun noPageIsEverAskedFor() {
        closes[10] = 100.0
        watch("opm > 1")
        check()
        assertEquals("no company page read in the last 7 days. Open TCS to read it", note().cannot)
        page(now - 8L * 24 * 3_600_000)
        check()
        assertFalse(note().cannot.isEmpty())
        assertNull(note().happened)
        page(now - 6L * 24 * 3_600_000)
        check()
        assertEquals(epoch(10), note().happened)
        assertTrue(note().detail, note().detail.startsWith("Company page read 4 Mar 2026, latest quarter "))
        assertEquals(0, requests)
    }

    @Test
    fun pricesAndTheNiftyAreNotAskedForEither() {
        closes[10] = 100.0
        watch("lead > 0 and delivery > 1")
        check()
        assertTrue(note().cannot.isNotEmpty())
        assertEquals(0, requests)
    }

    @Test
    fun aPageStillInMemoryAgesToo() {
        closes[10] = 100.0
        page(now)
        watch("opm > 1000")
        val steps = steps()
        runBlocking { checkNotes(steps) }
        assertEquals(epoch(10), note().checked)
        // The same process, eight days on.
        now = millis(18, 19)
        closes[18] = 100.0
        runBlocking { checkNotes(steps) }
        assertEquals("no company page read in the last 7 days. Open TCS to read it", note().cannot)
    }

    @Test
    fun savedWithoutAPageAndAlreadyTrueDoesNotRingWhenThePageComes() {
        closes[10] = 100.0
        watch("opm > 1")
        check(atSave = true)
        now = millis(12, 19)
        closes[11] = 100.0
        closes[12] = 100.0
        page(now)
        check()
        assertEquals(epoch(12), note().happened)
        assertTrue(note().atSave)
        assertTrue(rang.isEmpty())
    }

    @Test
    fun aSessionNotCheckedIsCheckedLaterAndRingsLate() {
        closes[9] = 505.0
        watch("close < 500")
        now = millis(9, 19)
        check(atSave = true)
        now = millis(10, 19)
        check()
        assertFalse(note().cannot.isEmpty())
        // The 10th arrives only the next day, after the price has recovered.
        closes[10] = 495.0
        closes[11] = 510.0
        now = millis(11, 19)
        check()
        assertEquals(epoch(10), note().happened)
        assertEquals(1, rang.size)
    }

    @Test
    fun aDayWithNoSyncIsCheckedToo() {
        closes[9] = 505.0
        watch("close < 500")
        now = millis(9, 19)
        check(atSave = true)
        closes[10] = 495.0
        closes[11] = 510.0
        now = millis(11, 19)
        check()
        assertEquals(epoch(10), note().happened)
    }

    @Test
    fun aRingStillToComeIsNotCalledRung() {
        closes[10] = 450.0
        watch("close < 500")
        mayRing = false
        check()
        assertFalse(ResearchNotes.state(note()), "will not ring again" in ResearchNotes.state(note()))
        mayRing = true
        check()
        assertTrue("will not ring again" in ResearchNotes.state(note()))
    }

    @Test
    fun aFullDiskDoesNotRingAtEveryCheck() {
        closes[10] = 450.0
        watch("close < 500")
        mayRing = false
        check()
        mayRing = true
        full = true
        check()
        check()
        assertTrue(rang.isEmpty())
        full = false
        check()
        check()
        assertEquals(1, rang.size)
    }

    @Test
    fun exDatesAreReadOnlyForAPriceConditionWhoseListStopsShort() {
        closes[10] = 450.0
        var reads = 0
        fun run() = runBlocking {
            val s = steps()
            checkNotes(NoteCheckSteps(s.notes, s.stored, s.files, s.events, { reads++; null }, s.facts, s.research, s.mayRing, s.notify, s.clock))
        }
        run()
        watch("opm > 1")
        run()
        assertEquals(0, reads)
        watch("close < 500")
        run()
        assertEquals(1, reads)
    }

    /** Saved on the 10th, whose close is not yet on the phone. */
    private fun savedBeforeTheCloseArrived() {
        closes[9] = 505.0
        watch("close < 500")
        check(atSave = true)
        assertFalse(note().cannot.isEmpty())
    }

    @Test
    fun onlyTheSavesOwnSessionCountsAsAtSave() {
        savedBeforeTheCloseArrived()
        closes[10] = 505.0
        closes[11] = 495.0
        now = millis(11, 19)
        check()
        check()
        assertEquals(epoch(11), note().happened)
        assertFalse(note().atSave)
        assertEquals(1, rang.size)
    }

    @Test
    fun theSavesSessionJudgedLateDoesNotRing() {
        savedBeforeTheCloseArrived()
        closes[10] = 495.0
        closes[11] = 495.0
        now = millis(11, 19)
        check()
        check()
        assertEquals(epoch(10), note().happened)
        assertTrue(rang.isEmpty())
        assertTrue(ResearchNotes.state(note()).startsWith("Already true when you saved it, on the close of 10 Mar 2026."))
    }

    @Test
    fun theSavesSessionIsStillAtSaveAfterALaterNo() {
        savedBeforeTheCloseArrived()
        // The 11th is in before the 10th is, and with nothing before it can be judged.
        closes.remove(9)
        closes[11] = 505.0
        now = millis(11, 19)
        check()
        closes[10] = 495.0
        check()
        assertTrue(note().atSave)
        assertTrue(rang.isEmpty())
    }

    @Test
    fun aPageReadLaterSaysItWasTrueAtTheFirstCheck() {
        closes[10] = 100.0
        watch("opm > 1")
        check(atSave = true)
        page(now)
        check()
        assertTrue(ResearchNotes.state(note()), ResearchNotes.state(note()).startsWith("Already true at the first check, on the close of 10 Mar 2026. It will not ring unless"))
        assertTrue(rang.isEmpty())
    }

    @Test
    fun aNoAtTheFirstCheckRingsAsUsualLater() {
        closes[10] = 100.0
        watch("opm > 1000")
        check(atSave = true)
        page(now)
        check()
        assertEquals(epoch(10), note().checked)
        val later = note()
        assertEquals(false, ResearchNotes.answered(later, true, epoch(11), atSave = false).rung)
    }

    @Test
    fun aSaveNeverJudgedDoesNotKeepLaterSessionsFromRinging() {
        savedBeforeTheCloseArrived()
        closes.clear()
        closes[27] = 495.0
        now = millis(27, 19)
        check()
        assertEquals(epoch(27), note().happened)
        assertEquals(1, rang.size)
    }

    @Test fun `a condition that a repair shows to have held already is noted and not rung`() = runBlocking {
        val notes = notes()
        assertTrue(notes.save("AAA", "", "it breaks", null, "close < 99.5"))
        closes[9] = 100.0
        closes[10] = 100.0
        checkNotes(steps(notes))
        assertNull(notes.note("AAA").happened)
        // Put right, the close already judged was under the line.
        closes[10] = 99.0
        rebaseNote(steps(notes), "AAA")
        assertEquals(epoch(10), notes.note("AAA").happened)
        now = millis(11, 19)
        closes[11] = 99.0
        checkNotes(steps(notes))
        assertTrue(rang.isEmpty())
    }
}
