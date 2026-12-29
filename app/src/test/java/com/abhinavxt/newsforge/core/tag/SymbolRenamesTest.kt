package com.abhinavxt.newsforge.core.tag

import org.junit.Assert.assertEquals
import org.junit.Test

class SymbolRenamesTest {

    @Test
    fun oldSymbolsBecomeTheNewOnes() {
        assertEquals("ETERNAL", SymbolRenames.current("ZOMATO"))
        assertEquals("LTM", SymbolRenames.current("LTIM"))
        assertEquals("TMPV", SymbolRenames.current("TATAMOTORS"))
        assertEquals("INFY", SymbolRenames.current("INFY"))
    }

    @Test
    fun mappingTwiceChangesNothing() {
        val once = SymbolRenames.current(SymbolRenames.OLD_TO_NEW.keys.toList() + "TMCV")
        assertEquals(once, SymbolRenames.current(once))
    }

    @Test
    fun aListHoldingBothNamesHoldsTheShareOnce() {
        assertEquals(listOf("ETERNAL", "INFY"), SymbolRenames.current(listOf("ZOMATO", "INFY", "ETERNAL")))
    }

    @Test
    fun theSeedsUseOnlySymbolsNseLists() {
        val listed = javaClass.getResource("/nse/seed-symbols.csv")!!.readText().lines()
            .mapTo(HashSet()) { it.substringBefore(',') }
        assertEquals(emptyList<String>(), SeedSymbols.ENTRIES.map { it.symbol }.filterNot { it in listed })
    }
}
