package com.abhinavxt.newsforge.widget

import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetSnapshotTest {

    @Test
    fun `snapshot survives encode and decode, pipes and newlines included`() {
        val snap = WidgetSnapshot(
            indices = listOf(Triple("NIFTY 50", 25526.0, -0.21), Triple("NIFTY BANK", 55210.5, null)),
            advances = 1200,
            declines = 900,
            movers = listOf("SBIN" to 2.4, "TCS" to -1.1),
            headline = "Results | beat\nestimates",
            atMillis = 1_766_000_000_000L,
        )
        val back = WidgetSnapshot.decode(snap.encode())
        assertEquals(snap.copy(headline = "Results / beat estimates"), back)
    }

    @Test
    fun `garbage decodes to an empty snapshot`() {
        assertEquals(WidgetSnapshot(), WidgetSnapshot.decode("x|y\ni|NIFTY|notanumber"))
    }
}
