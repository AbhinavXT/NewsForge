package com.abhinavxt.newsforge.data

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.research.StrengthChange
import com.abhinavxt.newsforge.core.research.StrengthChanges
import com.abhinavxt.newsforge.core.research.StrengthSnapshot
import com.abhinavxt.newsforge.core.research.Verdict
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** The first scores after the rules change are a new starting point, not news. */
class ScoreRulesChangeTest {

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

    /** Each call is the app started again over the same saved values. */
    private fun app() = StrengthRepository(phone, hollow(), hollow(), hollow(), hollow(), hollow())

    private fun weak(symbol: String, day: Int) = StrengthSnapshot(symbol, "2026-03-$day", 20, Verdict.WEAK, emptyMap())

    private fun strong(symbol: String, day: Int) = StrengthSnapshot(symbol, "2026-03-$day", 80, Verdict.STRONG, emptyMap())

    /** What the version before the rules change left: scores, and no number beside them. */
    private fun updatedPhone(vararg kept: StrengthSnapshot) {
        phone.getSharedPreferences("score_ledger", 0).edit().putString("snapshots", StrengthChanges.encode(kept.toList())).apply()
    }

    private fun sweep(vararg scores: StrengthSnapshot): List<String> = runBlocking {
        val told = mutableListOf<StrengthChange>()
        val changes = app().keepSnapshots(scores.toList(), held = setOf("AAA")) { told += it }
        assertEquals(changes, told)
        changes.map { it.symbol }
    }

    @Test fun `the first sweep after the change is silent and the next one rings`() {
        updatedPhone(strong("AAA", 10))
        assertEquals(emptyList<String>(), sweep(weak("AAA", 11)))
        assertEquals(20, app().latest().single().score)
        assertEquals(listOf("AAA"), sweep(strong("AAA", 12)))
    }

    @Test fun `a stock the first sweep missed is silent when its turn comes`() {
        updatedPhone(strong("AAA", 10), strong("BBB", 10))
        assertEquals(emptyList<String>(), sweep(weak("AAA", 11)))
        assertEquals(listOf("AAA"), sweep(strong("AAA", 12)))
        assertEquals(emptyList<String>(), sweep(weak("BBB", 13)))
        assertEquals(listOf("BBB"), sweep(strong("BBB", 14)))
    }

    @Test fun `a first sweep that scores nothing leaves the next one silent`() {
        updatedPhone(strong("AAA", 10))
        assertEquals(emptyList<String>(), sweep())
        assertEquals(emptyList<String>(), sweep(weak("AAA", 12)))
    }

    @Test fun `a fresh install rings on its second sweep`() {
        assertEquals(emptyList<String>(), sweep(strong("AAA", 10)))
        assertEquals(listOf("AAA"), sweep(weak("AAA", 11)))
    }
}
