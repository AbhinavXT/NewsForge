package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.portfolio.BalanceLimits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class BalancePreferencesTest {

    private val values = java.util.concurrent.ConcurrentHashMap<String, Any?>()

    private fun preferences() = BalancePreferences({ FakePreferences(values) }, Dispatchers.Unconfined)

    @Test
    fun defaultsUntilSomethingIsSaved() = runBlocking {
        assertEquals(BalanceLimits(0.20, 0.40, 0.60), preferences().limits.first())
    }

    @Test
    fun savedLimitsAreReadBackExactly() = runBlocking {
        preferences().save(BalanceLimits(0.15, 0.35, 0.55))
        assertEquals(BalanceLimits(0.15, 0.35, 0.55), preferences().limits.first())
    }

    @Test
    fun limitsAreStoredClamped() = runBlocking {
        preferences().save(BalanceLimits(0.01, 3.0, Double.NaN))
        assertEquals("0.05,1.0,0.6", values["limits"])
        assertEquals(BalanceLimits(0.05, 1.0, 0.60), preferences().limits.first())
    }

    @Test
    fun aDamagedValueFallsBackToTheDefaults() = runBlocking {
        values["limits"] = "x,9"
        assertEquals(BalanceLimits(0.20, 1.0, 0.60), preferences().limits.first())
    }
}
