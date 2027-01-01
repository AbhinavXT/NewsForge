package com.abhinavxt.newsforge.core.filing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageSizeTest {

    @Test
    fun aPageIsDrawnAtTheWidthShown() {
        assertEquals(1080 to 1528, PageSize.bitmap(595, 842, 1080))
    }

    @Test
    fun hugeAndOddPagesStayWithinTheLimits() {
        listOf(Triple(100_000, 100_000, 4320), Triple(595, 842, 4320), Triple(1, 100_000, 1080), Triple(100_000, 1, 4320), Triple(0, 0, 1080))
            .forEach { (w, h, shown) ->
                val (bw, bh) = PageSize.bitmap(w, h, shown)
                assertTrue("$w x $h: $bw x $bh", bw in 1..4096 && bh in 1..4096 && bw.toLong() * bh <= PageSize.MOST_PIXELS)
            }
    }
}
