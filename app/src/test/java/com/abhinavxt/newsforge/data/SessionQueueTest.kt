package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Locale

/** The one queue for daily files, and what a scan of the whole market may ask for. */
class SessionQueueTest {

    @get:Rule val folder = TemporaryFolder()

    private val today = LocalDate.of(2026, 1, 9)
    private var now = today.atTime(20, 0).atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()
    private val asked: MutableList<LocalDate> = Collections.synchronizedList(ArrayList())
    private var answer: suspend (LocalDate) -> DayFile = { DayFile.Csv(csv(it)) }

    private fun csv(day: LocalDate, vararg symbols: String = arrayOf("X")) =
        "SYMBOL, SERIES, DATE1, PREV_CLOSE, OPEN_PRICE, HIGH_PRICE, LOW_PRICE, CLOSE_PRICE, TTL_TRD_QNTY, DELIV_QTY, DELIV_PER\n" +
            symbols.joinToString("") { "$it, EQ, ${DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH).format(day)}, 99, 98, 101, 97, 100, 1000, 10, 40\n" }

    private fun files() = SessionFileRepository(File(folder.root, "sessions"), File(folder.root, "delivery"), { asked += it; answer(it) }, { now }, { now += it })

    private fun delivery(files: SessionFileRepository) =
        DeliveryRepository({ error("asked beside the queue") }, folder.root, CoroutineScope(Dispatchers.Default), files) { now }

    private val holidays = (0L..4L).map { LocalDate.of(2025, 12, 29).plusDays(it) }.toSet()

    @Test fun `unlisted holidays never stall a load, however many in a row`() = runBlocking {
        answer = { DayFile.of(csv(if (it in holidays) LocalDate.of(2025, 12, 26) else it), it) }
        assertEquals(22, files().load(22))
        assertTrue(files().days().none { it in holidays })
        asked.clear()
        files().load(22)
        assertEquals(emptyList<LocalDate>(), asked.toList())
    }

    @Test fun `the latest day's old file does not close it, and is asked once across the stages`() = runBlocking {
        answer = { if (it == today) DayFile.OtherDay else DayFile.Csv(csv(it)) }
        val files = files()
        files.load(5)
        files.load(10)
        assertEquals(1, asked.count { it == today })
        answer = { DayFile.Csv(csv(it)) }
        files().load(10)
        assertTrue(today in files().days())
    }

    @Test fun `delivery and the load never ask for a day twice`() = runBlocking {
        val gone = LocalDate.of(2026, 1, 6)
        answer = { delay(2); if (it == gone) DayFile.OtherDay else DayFile.Csv(csv(it)) }
        val files = files()
        val loading = async(Dispatchers.Default) { files.load(30) }
        val delivery = async(Dispatchers.Default) { delivery(files).sessions() }
        loading.await()
        delivery.await()
        assertEquals(asked.sorted(), asked.toSet().sorted())
    }

    @Test fun `delivery takes more than three unlisted holidays when each is proven`() = runBlocking {
        answer = { if (it in holidays) DayFile.OtherDay else DayFile.Csv(csv(it)) }
        val got = delivery(files()).sessions()
        assertEquals(holidays, got.closed)
        assertEquals(22, got.days.size)
    }

    @Test fun `a refusal to either pauses both for an hour`() = runBlocking {
        answer = { DayFile.Refused }
        delivery(files()).sessions()
        asked.clear()
        assertEquals(0, files().load(22))
        assertEquals(emptyList<LocalDate>(), asked.toList())
        now += 3_600_001
        answer = { DayFile.Failed }
        files().load(22)
        asked.clear()
        delivery(files()).sessions(soon = true)
        assertEquals(emptyList<LocalDate>(), asked.toList())
    }

    @Test fun `all NSE stocks are the companies of the newest file, and scanning them asks for nothing`(): Unit = runBlocking {
        val files = files()
        answer = { DayFile.Csv(csv(it, "SBIN", "TCS", "NIFTYBEES", "GOLDBEES")) }
        files.load(22)
        asked.clear()
        answer = { error("a scan asked for $it") }
        val scanFiles = ScanFiles(files) { setOf("SBIN", "TCS", "DELISTED") }
        val symbols = scanSymbols(ScanUniverse.ALL, setOf("GOLDBEES"), { error("asked for the members of $it") }, scanFiles)
        assertEquals(setOf("GOLDBEES", "SBIN", "TCS"), symbols)
        val bars = scanFiles.read(symbols).over(symbols, emptyMap(), null, now)
        assertEquals(22, bars.getValue("SBIN").size)

        val requests = ArrayList<String>()
        val fetcher = FeedFetcher(OkHttpClient.Builder().addInterceptor { requests += it.request().url.toString(); throw IOException() }.build())
        // Only search reads it, and it needs a Context that the JVM has none of.
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val directory = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, SymbolDirectory::class.java) as SymbolDirectory
        val facts = FactsRepository(
            ResearchRepository(fetcher, directory, folder.root) { now },
            MarketDataRepository(fetcher, ScanPreferences(FakePreferences())) { now },
            delivery(files),
        ) { now }
        val rules = ScanRule.BUILT_IN + ScanRule.MOVES.filter { !it.onlyToday } + ScanRule.SCREENS
        evaluateScans(symbols, bars, rules.filter { r -> r.formula?.facts.orEmpty().none { it.name == "STRENGTH" || it.name == "LEAD" } }, facts, { null }, now, awaitFiles = true)
        assertEquals(emptyList<String>(), requests)
        assertEquals(emptyList<LocalDate>(), asked.toList())
    }

    @Test fun `without the company list only followed stocks are scanned`() = runBlocking {
        assertEquals(setOf("A"), scanSymbols(ScanUniverse.ALL, setOf("A"), { error("members") }, ScanFiles(files()) { null }))
    }
}
