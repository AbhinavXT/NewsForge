package com.abhinavxt.newsforge.ui.scan

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Test

class ChosenScanTest {
    @Test
    fun `the chosen scan comes back from what was saved when the process ended`() {
        val saved = SavedStateHandle()
        chosenScan(saved).value = "custom-1"
        val restored = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        assertEquals("custom-1", chosenScan(restored).value)
    }
}
