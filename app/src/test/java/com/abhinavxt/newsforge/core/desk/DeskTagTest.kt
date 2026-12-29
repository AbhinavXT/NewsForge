package com.abhinavxt.newsforge.core.desk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskTagTest {

    @Test
    fun `every label a stored row can carry is under one chip`() {
        val under = DeskFilter.entries.flatMap { filter -> filter.tags.map { it to filter } }.toMap()
        assertEquals(
            mapOf(
                "Price" to DeskFilter.ALERTS, "Indicator" to DeskFilter.ALERTS, "Pre-open" to DeskFilter.ALERTS,
                "Insider" to DeskFilter.ALERTS, "Delivery" to DeskFilter.ALERTS,
                "Scan" to DeskFilter.SCANS, "Scan alert" to DeskFilter.SCANS, "Set-up" to DeskFilter.SCANS, "Board" to DeskFilter.SCANS,
                "Strategy" to DeskFilter.STRATEGIES, "Auto trader" to DeskFilter.STRATEGIES,
                "You" to DeskFilter.MINE, "Answer" to DeskFilter.MINE, "Scheduled" to DeskFilter.MINE,
            ),
            under,
        )
        assertTrue(DeskTag.entries.all { it.filter != DeskFilter.ALL })
    }
}
