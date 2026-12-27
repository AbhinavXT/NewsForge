package com.abhinavxt.newsforge.work

import com.abhinavxt.newsforge.core.scan.IndicatorAlert
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class IndicatorReadTest {

    @Test fun `alerts are read after their bars, which may have repaired what they were judged from`() = runBlocking {
        var stored = listOf(IndicatorAlert("1", "AAA", "", "close > 1", lastHeld = false))
        val (alerts, _) = readAfter({ stored }) { stored = stored.map { it.copy(lastHeld = true) } }
        assertEquals(true, alerts.single().lastHeld)
    }
}
