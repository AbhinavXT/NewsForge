package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.research.ScreenerParser
import com.abhinavxt.newsforge.core.tag.Sector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class HoldingSectorsTest {

    private fun page(symbol: String, industry: String) = ScreenerParser.parse(
        symbol,
        """<html><body><h1>$symbol Ltd</h1><ul id="top-ratios"><li><span class="name">Market Cap</span><span class="number">100</span></li></ul>
        <a title="Industry">$industry</a></body></html>""",
        0L,
    )

    @Test
    fun theListComesFirstThenTheSavedPageElseNothing() = runBlocking {
        val asked = mutableListOf<String>()
        val pages = mapOf("SAVED" to page("SAVED", "Pharmaceuticals"), "ODD" to page("ODD", "Diversified"))
        val sectors = HoldingSectors(
            listed = { if (it == "LISTED") Sector.IT else null },
            saved = { asked += it; pages[it] },
            io = Dispatchers.Unconfined,
        )
        assertEquals(
            mapOf("LISTED" to Sector.IT, "SAVED" to Sector.PHARMA),
            sectors.of(listOf("LISTED", "SAVED", "ODD", "NONE")),
        )
        assertEquals(listOf("SAVED", "ODD", "NONE"), asked)
    }
}
