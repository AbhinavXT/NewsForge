package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.scan.ScanRule
import org.junit.Assert.assertEquals
import org.junit.Test

class ChosenScanTest {

    @Test
    fun aScanIsChosenByIdAndAMissingOrDeletedOneGivesTheFirst() {
        val mine = ScanRule("custom:1", "Mine", emptyList(), custom = true)
        val first = ScanRule.PRESETS.first().id
        val saved = ScanSettings(custom = listOf(mine))
        assertEquals("custom:1", saved.chosen("custom:1"))
        assertEquals(first, saved.chosen("custom:2"))
        assertEquals(first, ScanSettings().chosen("custom:1"))
        assertEquals(ScanRule.BUILT_IN.last().id, saved.chosen(ScanRule.BUILT_IN.last().id))
    }
}
