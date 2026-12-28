package com.abhinavxt.newsforge.ui.home

import com.abhinavxt.newsforge.core.home.HomePin
import com.abhinavxt.newsforge.core.home.PinScreen
import com.abhinavxt.newsforge.core.lists.NamedList
import com.abhinavxt.newsforge.data.ScanSettings
import com.abhinavxt.newsforge.ui.nav.Detail
import com.abhinavxt.newsforge.ui.nav.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HomePinTargetTest {
    @Test
    fun eachKindLeadsToItsScreen() {
        assertEquals(PinTarget.Open(Detail.Scans("custom:1")), HomePin.Scan("custom:1").target())
        assertEquals(PinTarget.Open(Detail.Lists("list-3")), HomePin.NamedList("list-3").target())
        assertEquals(PinTarget.Open(Detail.Symbol("INFY")), HomePin.Stock("INFY").target())
        assertEquals(PinTarget.Switch(Tab.CALENDAR), HomePin.Screen(PinScreen.CALENDAR).target())
        PinScreen.entries.forEach { assertNotNull(HomePin.Screen(it).target()) }
        assertNull(HomePin.Unknown("""{"alert":"7"}""").target())
    }

    @Test
    fun aDeletedScanOrListHasNoName() {
        val names = PinNames(ScanSettings(), listOf(NamedList("list-1", "Banks")))
        assertEquals("Banks", names.of(HomePin.NamedList("list-1")))
        assertNull(names.of(HomePin.NamedList("list-2")))
        assertNull(names.of(HomePin.Scan("custom:gone")))
        assertEquals("Scan no longer saved", spokenPin(HomePin.Scan("custom:gone"), null, null))
        assertEquals("Stock INFY, price not available", spokenPin(HomePin.Stock("INFY"), "INFY", null))
    }
}
