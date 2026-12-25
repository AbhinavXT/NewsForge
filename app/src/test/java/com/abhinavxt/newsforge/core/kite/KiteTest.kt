package com.abhinavxt.newsforge.core.kite

import com.abhinavxt.newsforge.core.quote.Candle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class KiteTest {

    @Test
    fun `holdings count unsettled shares and positions skip closed ones`() {
        val h = Kite.holdings("""{"data":[{"tradingsymbol":"INFY","quantity":10,"t1_quantity":5,"average_price":1500.5,"last_price":1600,"pnl":1492.5},{"tradingsymbol":"SOLD","quantity":0,"t1_quantity":0}]}""")
        assertEquals(15, h.single().quantity)
        assertEquals(24_000.0, h.single().value, 0.0)
        val p = Kite.positions("""{"data":{"net":[{"tradingsymbol":"SBIN","quantity":-50,"average_price":800,"last_price":790,"product":"MIS","pnl":500},{"tradingsymbol":"X","quantity":0}],"day":[]}}""")
        assertEquals(-50, p.single().quantity)
        assertTrue(Kite.holdings("""{"status":"error"}""").isEmpty())
    }

    @Test
    fun `sips come soonest first, undated last`() {
        val s = Kite.sips("""{"data":[{"fund":"C","next_instalment":""},{"fund":"B","next_instalment":"2027-01-10","instalment_amount":2000,"frequency":"monthly","status":"ACTIVE"},{"fund":"A","next_instalment":"2027-01-05 00:00:00","status":"PAUSED"}]}""")
        assertEquals(listOf("A", "B", "C"), s.map { it.fund })
        assertEquals(listOf(false, true, false), s.map { it.active })
    }

    @Test
    fun `tokens come from ordinary shares, commas in names and all`() {
        val csv = "instrument_token,exchange_token,tradingsymbol,name,last_price,expiry,strike,tick_size,lot_size,instrument_type,segment,exchange\n" +
            "408065,1594,INFY,\"INFOSYS, LTD\",0,,0,0.05,1,EQ,NSE,NSE\n256265,1001,NIFTY 50,NIFTY 50,0,,0,0,0,EQ,INDICES,NSE"
        assertEquals(mapOf("INFY" to 408065), Kite.tokens(csv))
    }

    @Test
    fun `live packets are read in paise and a cut-off message is safe`() {
        fun packet(token: Int) = ByteBuffer.allocate(44).apply {
            listOf(token, 160_050, 1, 159_000, 12345, 0, 0, 158_000, 161_000, 157_000, 155_000).forEach(::putInt)
        }.array()
        val message = ByteBuffer.allocate(2 + 2 * 46).putShort(2).putShort(44).put(packet(7)).putShort(44).put(packet(99)).array()
        val tick = Kite.ticks(message, mapOf(7 to "INFY"), 1L).single()
        assertEquals(1600.5, tick.ltp!!, 0.0)
        assertEquals(1550.0, tick.previousClose!!, 0.0)
        assertEquals(12345L, tick.volume)
        assertEquals(0, Kite.ticks(message.copyOf(30), mapOf(7 to "INFY"), 1L).size)
        assertTrue(Kite.ticks(byteArrayOf(0), emptyMap(), 1L).isEmpty())
    }

    @Test
    fun `the login proof matches a known digest`() {
        // SHA-256 of "abc".
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Kite.checksum("a", "b", "c"))
    }

    @Test
    fun `the trailing stop rises with the price and never falls back`() {
        fun bars(n: Int, close: (Int) -> Double) = List(n) { i -> close(i).let { Candle(i * 86_400_000L, it, it + 1, it - 1, it, 1.0) } }
        val stop = Kite.trailingStop(bars(80) { 100.0 + it }, 179.0)!!
        assertEquals(180 - 3 * 2.0, stop.price, 0.2)
        val dipped = Kite.trailingStop(bars(81) { if (it == 80) 176.0 else 100.0 + it }, 176.0)!!
        assertTrue(dipped.price >= stop.price - 1e-9)
        assertNull(Kite.trailingStop(bars(20) { 100.0 }, 100.0))
    }
}
