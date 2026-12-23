package com.abhinavxt.newsforge.core.rollup

import com.abhinavxt.newsforge.core.tag.Sector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TreemapTest {

    private val unit = Rect01(0.0, 0.0, 1.0, 1.0)

    @Test
    fun `areas are proportional to weights and tile the square`() {
        val weights = listOf(6.0, 6.0, 4.0, 3.0, 2.0, 2.0, 1.0)
        val rects = Treemap.squarify(weights, unit)
        val total = weights.sum()
        rects.zip(weights).forEach { (r, w) -> assertEquals(w / total, r.w * r.h, 1e-9) }
        assertEquals(1.0, rects.sumOf { it.w * it.h }, 1e-9)
        rects.forEach { r ->
            assertTrue(r.x >= -1e-9 && r.y >= -1e-9 && r.x + r.w <= 1 + 1e-9 && r.y + r.h <= 1 + 1e-9)
        }
    }

    @Test
    fun `tiles come out near square`() {
        val rects = Treemap.squarify(List(16) { 1.0 }, unit)
        rects.forEach { r -> assertTrue(maxOf(r.w / r.h, r.h / r.w) < 2.5) }
    }

    @Test
    fun `grouped layout keeps each sector's tiles inside its block`() {
        val tiles = listOf(
            HeatTile("A", "A", 1.0, 5.0, null, Sector.BANKING),
            HeatTile("B", "B", -1.0, 3.0, null, Sector.BANKING),
            HeatTile("C", "C", 2.0, 4.0, null, Sector.NBFC),
        )
        val groups = Heatmap.layout(tiles, grouped = true)
        assertEquals(2, groups.size)
        for (g in groups) for ((_, r) in g.tiles) {
            assertTrue(r.x >= g.rect.x - 1e-9 && r.x + r.w <= g.rect.x + g.rect.w + 1e-9)
            assertTrue(r.y >= g.rect.y - 1e-9 && r.y + r.h <= g.rect.y + g.rect.h + 1e-9)
        }
        val bank = groups.first { it.sector == Sector.BANKING }
        assertEquals((1.0 * 5 - 1.0 * 3) / 8, bank.changePercent, 1e-9)
    }
}
