package com.abhinavxt.newsforge.core.ta

import com.abhinavxt.newsforge.core.quote.Candle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class ChartStudiesTest {

    /** A wavy uptrend with realistic ranges and volume, 300 daily bars. */
    private val bars: List<Candle> = (0 until 300).map { i ->
        val mid = 100 + i * 0.3 + 8 * sin(i / 9.0)
        val open = mid + sin(i * 1.7)
        val close = mid + sin(i * 2.3 + 1)
        Candle(
            openTimeMillis = 1_700_000_000_000L + i * 86_400_000L,
            open = open,
            high = maxOf(open, close) + 1 + (i % 5) * 0.2,
            low = minOf(open, close) - 1 - (i % 3) * 0.2,
            close = close,
            volume = 100_000.0 + (i % 7) * 20_000,
        )
    }
    private val ctx = StudyContext(bars, intraday = false)

    private fun run(id: String, params: List<Double>? = null): StudyResult {
        val def = ChartStudies.byId(id)!!
        return def.compute(ctx, params ?: def.defaults())
    }

    private fun last(r: StudyResult, label: String) = r.series.first { it.label == label }.values.last()!!

    @Test
    fun `every study runs and returns one value per bar`() {
        for (def in ChartStudies.all) {
            val r = def.compute(ctx, def.defaults())
            assertTrue(def.id, r.series.isNotEmpty())
            // A trend's other side can be empty for a whole uptrend; the study as a whole cannot.
            assertTrue("${def.id} all empty", r.series.any { s -> s.values.any { it != null } })
            for (s in r.series) {
                assertEquals("${def.id} ${s.label}", bars.size, s.values.size)
                assertTrue("${def.id} ${s.label} non-finite", s.values.all { it == null || it.isFinite() })
            }
        }
    }

    @Test
    fun `catalogue ids are unique and sorted by name`() {
        assertEquals(ChartStudies.all.size, ChartStudies.all.map { it.id }.toSet().size)
        assertEquals(ChartStudies.all.map { it.name.lowercase() }.sorted(), ChartStudies.all.map { it.name.lowercase() })
        assertTrue(ChartStudies.all.size >= 70)
    }

    @Test
    fun `RSI, MACD and MFI agree with the app's existing indicators`() {
        val closes = bars.map { it.close }
        assertEquals(Indicators.rsi(closes).last()!!, last(run("rsi"), "RSI"), 1e-6)
        val macd = Indicators.macd(closes)
        assertEquals(macd.line.last()!!, last(run("macd"), "MACD"), 1e-6)
        assertEquals(macd.signal.last()!!, last(run("macd"), "Signal"), 1e-6)
        assertEquals(Indicators.mfi(bars).last()!!, last(run("mfi"), "MFI"), 1e-6)
        assertEquals(Studies.atr(bars).last()!!, last(run("atr"), "ATR"), 1e-6)
    }

    @Test
    fun `averages match their definitions`() {
        val closes = bars.map { it.close }
        assertEquals(closes.takeLast(9).average(), last(run("sma"), "MA"), 1e-9)
        val w = closes.takeLast(5).mapIndexed { k, v -> v * (k + 1) }.sum() / 15
        assertEquals(w, last(run("wma", listOf(5.0)), "WMA"), 1e-9)
        assertNull(run("ema", listOf(20.0)).series[0].values[18])
        assertNotNull(run("ema", listOf(20.0)).series[0].values[19])
        val bb = run("bb")
        assertTrue(last(bb, "Upper") > last(bb, "Basis"))
        assertTrue(last(bb, "Lower") < last(bb, "Basis"))
    }

    @Test
    fun `bounded oscillators stay in range`() {
        for ((id, lo, hi) in listOf(Triple("rsi", 0.0, 100.0), Triple("stoch", 0.0, 100.0), Triple("willr", -100.0, 0.0), Triple("mfi", 0.0, 100.0), Triple("aroon", 0.0, 100.0))) {
            run(id).series.flatMap { it.values }.filterNotNull().forEach { assertTrue("$id $it", it in lo - 1e-9..hi + 1e-9) }
        }
    }

    @Test
    fun `supertrend sits below price in an uptrend and flips in a fall`() {
        val st = run("supertrend")
        assertNotNull(st.series.first { it.label.endsWith("up") }.values.last())
        val falling = bars.mapIndexed { i, c -> c.copy(open = 500.0 - i, close = 499.0 - i, high = 501.0 - i, low = 498.0 - i) }
        val down = ChartStudies.byId("supertrend")!!.compute(StudyContext(falling, false), listOf(10.0, 3.0))
        assertNotNull(down.series.first { it.label.endsWith("down") }.values.last())
        assertTrue(down.series.first { it.label.endsWith("down") }.values.last()!! > falling.last().close)
    }

    @Test
    fun `52-week lines use the year range when the chart knows it`() {
        val r = ChartStudies.byId("hl52")!!.compute(ctx.copy(yearHigh = 999.0, yearLow = 1.0), emptyList())
        assertEquals(999.0, r.series[0].values.last()!!, 0.0)
        assertEquals(1.0, r.series[1].values.last()!!, 0.0)
    }

    @Test
    fun `ichimoku spans lead by the displacement`() {
        val r = run("ichimoku")
        assertEquals(25, r.series.first { it.label == "Span A" }.offset)
    }

    @Test
    fun `instances round trip through their preference string`() {
        val list = ChartStudies.defaults + StudyInstance(9, "bb", listOf(20.0, 2.5))
        val back = StudyInstance.decode(StudyInstance.encode(list))!!
        assertEquals(list.map { it.id to it.params }, back.map { it.id to it.params })
        assertEquals("EMA 20", ChartStudies.byId("ema")!!.title(listOf(20.0)))
        assertEquals("BB 20 2.5", ChartStudies.byId("bb")!!.title(listOf(20.0, 2.5)))
        // An id this build does not know is dropped, not guessed at.
        assertEquals(1, StudyInstance.decode("nope:1;rsi:14")!!.size)
    }
}
