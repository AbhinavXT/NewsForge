package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.notify.WatchTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PositionSnapshotsTest {

    private fun holding(symbol: String, quantity: Int, price: Double, t1: Int = 0) =
        """{"tradingsymbol":"$symbol","quantity":$quantity,"t1_quantity":$t1,"last_price":$price}"""

    private fun position(symbol: String, quantity: Int, product: String, exchange: String = "NSE") =
        """{"tradingsymbol":"$symbol","quantity":$quantity,"product":"$product","exchange":"$exchange"}"""

    private fun holdings(vararg rows: String) = """{"status":"success","data":[${rows.joinToString(",")}]}"""

    private fun positions(vararg rows: String) = """{"status":"success","data":{"net":[${rows.joinToString(",")}]}}"""

    private fun read(held: String?, open: String?) = PositionSnapshots.fromKite(held, open, 5L)

    @Test
    fun `delivery is holding, leveraged and derivative positions are leveraged on the underlying`() {
        val snapshot = read(
            holdings(holding("INFY", 10, 1500.0), holding("RELIANCE", 1, 1000.0)),
            positions(
                position("RELIANCE26JANFUT", -250, "NRML", "NFO"),
                position("SBIN", 5, "MIS"),
                position("BEL", 20, "CNC"),
                position("ITC", -3, "CNC"),
                position("TCS", 0, "MIS"),
            ),
        )!!
        assertEquals(
            mapOf("INFY" to WatchTier.HOLDING, "RELIANCE" to WatchTier.LEVERAGED, "SBIN" to WatchTier.LEVERAGED, "BEL" to WatchTier.HOLDING),
            snapshot.tiers,
        )
        assertEquals(5L, snapshot.takenAtMillis)
    }

    @Test
    fun `weights are each holding's share of the holdings, unsettled shares counted`() {
        val snapshot = read(holdings(holding("INFY", 2, 100.0, t1 = 1), holding("ITC", 1, 100.0)), positions())!!
        assertEquals(mapOf("INFY" to 75.0, "ITC" to 25.0), snapshot.weights)
    }

    @Test
    fun `weights are omitted when the holdings are worth nothing`() {
        assertTrue(read(holdings(holding("INFY", 2, 0.0)), positions())!!.weights.isEmpty())
    }

    @Test
    fun `an empty account is a snapshot that clears`() {
        val snapshot = read(holdings(), positions())!!
        assertTrue(snapshot.isEmpty)
    }

    @Test
    fun `a failed read is no snapshot at all`() {
        assertNull(read(null, positions()))
        assertNull(read(holdings(), null))
        assertNull(read("""{"status":"error","message":"Login"}""", positions()))
        assertNull(read(holdings(), """{"status":"success","data":null}"""))
        assertNull(read("<html>", positions()))
    }

    @Test
    fun `contract names give their underlying`() {
        assertEquals("M&M", PositionSnapshots.underlying("M&M26JANFUT", "NFO"))
        assertEquals("NIFTY", PositionSnapshots.underlying("NIFTY2611524000CE", "NFO"))
        assertEquals("BAJAJ-AUTO", PositionSnapshots.underlying("BAJAJ-AUTO26FEB9000PE", "BFO"))
        assertEquals("360ONE", PositionSnapshots.underlying("360ONE", "NSE"))
    }

    @Test
    fun `digits in a name are not its expiry, with or without Kite's list`() {
        val contracts = mapOf(
            "360ONE24DECFUT" to "360ONE", "360ONE24DEC1000CE" to "360ONE", "M&M24DECFUT" to "M&M",
            "BAJAJ-AUTO24DEC9000PE" to "BAJAJ-AUTO", "NIFTY24D0524000CE" to "NIFTY",
            "BANKNIFTY2510152000PE" to "BANKNIFTY", "RELIANCE24DECFUT" to "RELIANCE",
        )
        for (known in listOf(emptySet(), contracts.values.toSet() + "NIFTYNXT50")) {
            for ((contract, name) in contracts) assertEquals(contract, name, PositionSnapshots.underlying(contract, "NFO", known))
        }
    }

    @Test
    fun `Kite's list is matched by its longest name`() {
        assertEquals("AB12CD", PositionSnapshots.underlying("AB12CD25JANFUT", "NFO", setOf("AB", "AB12CD")))
        val snapshot = PositionSnapshots.fromKite(holdings(), positions(position("360ONE24DECFUT", 1, "NRML", "NFO")), 5L, setOf("360ONE"))!!
        assertEquals(mapOf("360ONE" to WatchTier.LEVERAGED), snapshot.tiers)
    }
}
