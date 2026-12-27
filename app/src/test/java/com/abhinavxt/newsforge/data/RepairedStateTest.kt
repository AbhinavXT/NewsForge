package com.abhinavxt.newsforge.data

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.StrengthSnapshot
import com.abhinavxt.newsforge.core.research.Verdict
import com.abhinavxt.newsforge.core.scan.IndicatorAlert
import com.abhinavxt.newsforge.core.scan.IndicatorAlerts
import com.abhinavxt.newsforge.core.scan.ScanDigest
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.Watched
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** What the strategies and the scores keep of a stock whose history was put right. */
class RepairedStateTest {

    private class Phone : ContextWrapper(null) {
        lateinit var files: HashMap<String, FakePreferences>
        override fun getApplicationContext(): Context = this
        override fun getCacheDir() = java.io.File("unused")
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = files.getOrPut(name) { FakePreferences() }
    }

    /** Made without a constructor: for a Context, which the JVM has none of, and for what these tests never ask. */
    private inline fun <reified T> hollow(): T {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, T::class.java) as T
    }

    private val phone = hollow<Phone>().apply { files = HashMap() }
    private val today = LocalDate.of(2026, 3, 11)

    private fun bars(closes: List<Double>, last: LocalDate) = closes.mapIndexed { i, c ->
        val day = last.minusDays((closes.size - 1 - i).toLong())
        Candle(day.atTime(9, 15).atZone(MarketClock.ZONE).toInstant().toEpochMilli(), c, c, c, c, 1.0)
    }

    @Test fun `a sell on the day of the repair is still told`() {
        val strategies = StrategyRepository(phone, hollow(), hollow())
        val watched = Watched(Strategy.entries.first(), Strategy.entries.first().params.map { it.default })
        strategies.toggle(watched)
        val closes = MutableList(300) { 100.0 + it }
        while (watched.strategy.positions(bars(closes, today), watched.params).last()) closes += closes.last() * 0.97
        val right = bars(closes, today)
        val before = right.dropLast(1)
        val wrong = bars(List(300) { 1000.0 - it }, today.minusDays(1))
        assertTrue(watched.strategy.positions(before, watched.params).last())

        strategies.flips(mapOf("AAA" to wrong))
        strategies.lastDay = ScanDigest.dayOf(before.last().openTimeMillis)
        // The repair brings today's bar with it, which is not to be taken for judged.
        strategies.rebase("AAA", right)
        assertEquals(listOf(false), strategies.flips(mapOf("AAA" to right)).map { it.buy })
    }

    @Test fun `an indicator alert that cannot be judged again says so until it is next judged`() {
        val repo = IndicatorAlertRepository(phone)
        repo.add(IndicatorAlert("1", "AAA", "", "close > sma(20)", lastHeld = false))
        // Too few sessions before today on the repaired bars to say where it stood.
        repo.rebase("AAA", bars(List(10) { 100.0 }, today), null, today)
        val note = "Not checked on 11 Mar: the price history was corrected for a split or bonus."
        assertEquals(note, IndicatorAlerts.skippedNote(repo.alerts.value.single()))

        fun check(day: LocalDate): Int {
            val rising = bars(List(30) { 100.0 + it }, day)
            val now = day.atTime(11, 0).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
            val (next, hits) = IndicatorAlerts.check(IndicatorAlertRepository(phone).alerts.value, mapOf("AAA" to rising), emptyMap(), now)
            repo.applyCheck(next)
            return hits.size
        }
        // Judged first the next day: that is the check passed over, and it does not ring though the formula holds.
        assertEquals(0, check(today.plusDays(1)))
        assertEquals(note.replace("11 Mar", "12 Mar"), IndicatorAlerts.skippedNote(IndicatorAlertRepository(phone).alerts.value.single()))
        assertEquals(0, check(today.plusDays(1)))
        assertEquals(note.replace("11 Mar", "12 Mar"), IndicatorAlerts.skippedNote(repo.alerts.value.single()))
        assertEquals(0, check(today.plusDays(2)))
        assertNull(IndicatorAlerts.skippedNote(IndicatorAlertRepository(phone).alerts.value.single()))
    }

    @Test fun `a repaired stock keeps its score and is not compared with it once`() = runBlocking {
        val scores = StrengthRepository(phone, hollow(), hollow(), hollow(), hollow(), hollow())
        fun score(day: Int, value: Int, verdict: Verdict) = StrengthSnapshot("AAA", "2026-03-$day", value, verdict, emptyMap())
        scores.keepSnapshots(listOf(score(10, 80, Verdict.STRONG)))
        scores.restated("AAA")
        assertEquals(listOf(80), scores.latest().map { it.score })
        assertTrue(scores.keepSnapshots(listOf(score(11, 20, Verdict.WEAK))).isEmpty())
        assertEquals(1, scores.keepSnapshots(listOf(score(12, 80, Verdict.STRONG))).size)
    }

    @Test fun `a repair told while scores are being kept waits for them and is not lost`() = runBlocking {
        val scores = StrengthRepository(phone, hollow(), hollow(), hollow(), hollow(), hollow())
        fun score(symbol: String, day: Int, value: Int, verdict: Verdict) = StrengthSnapshot(symbol, "2026-03-$day", value, verdict, emptyMap())
        scores.keepSnapshots(listOf(score("AAA", 10, 80, Verdict.STRONG), score("BBB", 10, 80, Verdict.STRONG)))
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        // Held inside the write, between reading what was restated and writing it back.
        val keeping = launch {
            scores.keepSnapshots(listOf(score("AAA", 11, 20, Verdict.WEAK))) {
                inside.complete(Unit)
                release.await()
            }
        }
        inside.await()
        val telling = launch { scores.restated("BBB") }
        repeat(3) { yield() }
        assertFalse(telling.isCompleted)
        release.complete(Unit)
        joinAll(keeping, telling)
        assertTrue(scores.keepSnapshots(listOf(score("BBB", 12, 20, Verdict.WEAK))).isEmpty())
    }

    @Test fun `the dated note goes when the alert rings and when it is armed again`() {
        val repo = IndicatorAlertRepository(phone)
        fun at(day: LocalDate, hour: Int) = day.atTime(hour, 0).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
        fun check(closes: List<Double>, now: Long): Int {
            val (next, hits) = IndicatorAlerts.check(repo.alerts.value, mapOf("AAA" to bars(closes, today)), emptyMap(), now)
            repo.applyCheck(next)
            return hits.size
        }
        fun note() = IndicatorAlerts.skippedNote(repo.alerts.value.single())
        repo.add(IndicatorAlert("1", "AAA", "", "close > sma(20)", lastHeld = false, repeat = true))
        repo.rebase("AAA", bars(List(10) { 100.0 }, today), null, today)
        // Passed over, then judged "no" later the same day: the note stays for the day.
        assertEquals(0, check(List(30) { 100.0 - it }, at(today, 11)))
        assertTrue(note() != null)
        // Rings the same day: the note goes with it.
        assertEquals(1, check(List(30) { 100.0 + it }, at(today, 14)))
        assertNull(note())

        // Armed again by the reader: the note goes too.
        repo.add(IndicatorAlert("2", "BBB", "", "close > sma(20)", lastHeld = false))
        repo.rebase("BBB", bars(List(10) { 100.0 }, today), null, today)
        val noted = repo.alerts.value.single { it.id == "2" }
        assertTrue(IndicatorAlerts.skippedNote(noted) != null)
        repo.rearm("2")
        assertNull(IndicatorAlerts.skippedNote(repo.alerts.value.single { it.id == "2" }))
    }
}
