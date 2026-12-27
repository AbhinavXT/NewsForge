package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.research.ForecastDraft
import org.junit.Assert.assertEquals
import org.junit.Test

class ForecastRepositoryTest {
    private val values = HashMap<String, Any?>()
    private fun open(map: HashMap<String, Any?> = values) = ForecastRepository(FakePreferences(map)) { 1000 }

    @Test fun `what is typed is there after a restart, wrong characters and all`() {
        open().set(ForecastDraft("tcs", growth = "1,\t\"x\n", pe = "", years = 10))
        assertEquals(ForecastDraft("TCS", "1,\t\"x\n", null, "", 10, 1000), open().get("TCS"))
    }

    @Test fun `nothing changed is nothing stored`() {
        val store = open()
        store.set(ForecastDraft("TCS", growth = "1"))
        store.set(ForecastDraft("TCS"))
        assertEquals("", store.export())
        assertEquals(ForecastDraft("TCS"), store.get("TCS"))
    }

    @Test fun `a restore adds other stocks, the phone wins, and lines it cannot read are kept`() {
        val old = open(HashMap()).apply {
            set(ForecastDraft("TCS", growth = "1"))
            set(ForecastDraft("SBIN", pe = "9"))
        }
        val phone = open().apply { set(ForecastDraft("TCS", growth = "2")) }
        val file = old.export() + "\nfrom a later version"
        assertEquals(1, phone.restore(file))
        assertEquals(0, phone.restore(file))
        assertEquals("2", open().get("TCS").growth)
        assertEquals("9", open().get("SBIN").pe)
        assertEquals(1, open().export().lines().count { it == "from a later version" })
        phone.set(ForecastDraft("SBIN"))
        assertEquals(1, open().export().lines().count { it == "from a later version" })
    }
}
