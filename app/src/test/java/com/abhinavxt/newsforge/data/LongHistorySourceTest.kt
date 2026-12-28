package com.abhinavxt.newsforge.data

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.quote.BarSource
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate

/** The long history remembers where it came from, and its values are what the source sent. */
class LongHistorySourceTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class Phone : ContextWrapper(null) {
        lateinit var cache: File
        override fun getApplicationContext(): Context = this
        override fun getCacheDir() = cache
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = FakePreferences()
    }

    /** Made without a constructor: for a Context, which the JVM has none of, and for what these tests never ask. */
    private inline fun <reified T> hollow(): T {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, T::class.java) as T
    }

    private val last = LocalDate.of(2026, 3, 27)
    private val now = at(last.plusDays(1))
    private val bars = generateSequence(last) { it.minusDays(1) }.filter(MarketClock::isTradingDay).take(100).toList().asReversed()
        .mapIndexed { i, day -> Candle(at(day), 100.0 + i, 101.0 + i, 99.0 + i, 100.0 + i, 1_000.0) }

    private fun at(day: LocalDate) = day.atTime(9, 15).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    private fun repository(broker: List<Candle>?, exchange: List<Candle>?) = StrategyRepository(
        hollow<Phone>().also { it.cache = temp.root },
        hollow(),
        hollow(),
        clock = { now },
        broker = { _, _ -> broker },
        exchange = { _, _ -> exchange },
    )

    private val file get() = File(temp.root, "long_history/AAA.csv")

    private fun hold(text: String, written: Long = now) {
        file.parentFile!!.mkdirs()
        file.writeText(text)
        file.setLastModified(written)
    }

    @Test
    fun `the source is stored and read back, and the values are as sent`() = runBlocking {
        for ((broker, source) in listOf(bars to BarSource.ZERODHA, null to BarSource.NSE)) {
            file.delete()
            val first = repository(broker, bars).longHistory("AAA")
            assertEquals(source, first.source)
            assertEquals(bars, first.bars)
            val again = repository(null, null)
            assertEquals(source, again.longHistory("AAA").source)
            assertEquals(bars, again.longBars("AAA"))
            assertEquals(source, again.longHistory("AAA", upTo = 0).source)
        }
    }

    @Test
    fun `a file from before the source was written down reads as unknown`() = runBlocking {
        hold(StrategyRepository.encode(bars))
        val read = repository(null, null).longHistory("AAA")
        assertEquals(BarSource.UNKNOWN, read.source)
        assertEquals(bars, read.bars)
    }

    @Test
    fun `a top-up keeps the source only when it is the same one`() = runBlocking {
        val old = bars.dropLast(3)
        for ((held, broker, expected) in listOf(
            Triple("NSE", null, BarSource.NSE),
            Triple("NSE", bars.takeLast(10), BarSource.UNKNOWN),
            Triple("ZERODHA", null, BarSource.UNKNOWN),
            Triple("ZERODHA", bars.takeLast(10), BarSource.ZERODHA),
        )) {
            hold("${StrategyRepository.SOURCE_LINE}$held\n${StrategyRepository.encode(old)}", written = old.last().openTimeMillis + 12 * 3_600_000L)
            val read = repository(broker, bars.takeLast(10)).longHistory("AAA")
            assertEquals("$held $expected", expected, read.source)
            assertEquals(bars, read.bars)
        }
    }
}
