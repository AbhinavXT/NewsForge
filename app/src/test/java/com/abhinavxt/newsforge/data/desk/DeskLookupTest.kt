package com.abhinavxt.newsforge.data.desk

import com.abhinavxt.newsforge.core.tag.SymbolEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeskLookupTest {

    private val found = listOf(
        SymbolEntry("BELRISE", "Belrise"), SymbolEntry("RELIANCE", "Reliance", aliases = listOf("RIL")),
    )

    @Test
    fun `only an exact ticker or alias is taken`() {
        assertNull(DeskLookup.exact("BEL", found))
        assertEquals("BELRISE", DeskLookup.exact("belrise", found)?.symbol)
        assertEquals("RELIANCE", DeskLookup.exact("ril", found)?.symbol)
    }
}
