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

    // The answers below are Zerodha's own published samples, shortened.
    private val trades = """{"status":"success","data":[
        {"trade_id":"10000000","order_id":"200000000000000","exchange":"NSE","tradingsymbol":"SBIN","instrument_token":779521,"product":"CNC","average_price":420.65,"quantity":1,"transaction_type":"BUY","fill_timestamp":"2021-05-31 09:16:39","order_timestamp":"09:16:39"},
        {"trade_id":"10000001","order_id":"200000000000000","exchange":"NSE","tradingsymbol":"SBIN","product":"CNC","average_price":422.65,"quantity":3,"transaction_type":"BUY","fill_timestamp":"2021-05-31 09:16:41"},
        {"trade_id":"40000000","order_id":"500000000000000","exchange":"CDS","tradingsymbol":"USDINR21JUNFUT","product":"MIS","average_price":72.755,"quantity":1,"transaction_type":"BUY","fill_timestamp":"2021-05-31 11:18:27"}]}"""

    @Test
    fun `only share trades are read, and an order in pieces is asked about once`() {
        val fills = Kite.fills(trades)
        assertEquals(listOf("NSE10000000", "NSE10000001"), fills.map { it.id })
        assertEquals("2021-05-31T03:46:39Z", java.time.Instant.ofEpochMilli(fills[0].atMillis).toString())
        val asked = org.json.JSONArray(Kite.chargesQuestion(fills)).getJSONObject(0)
        assertEquals(4, asked.getInt("quantity"))
        assertEquals(422.15, asked.getDouble("average_price"), 1e-9)
        val note = """{"data":[{"transaction_type":"BUY","tradingsymbol":"SBIN","quantity":4,"charges":{"brokerage":0,"gst":{"total":0.0033},"total":0.58}}]}"""
        assertEquals(mapOf("200000000000000" to 0.58), Kite.charges(note, fills))
        assertTrue(Kite.charges("""{"data":[]}""", fills).isEmpty())
    }

    @Test
    fun `cash and the cost of an order`() {
        assertEquals(99725.05, Kite.freeCash("""{"data":{"equity":{"enabled":true,"net":99725.05,"available":{"cash":245431.6}}}}""")!!, 0.0)
        assertNull(Kite.freeCash("""{"data":{}}"""))
        assertEquals(listOf(KiteCost(1498.0, 1.79255122)), Kite.costs("""{"data":[{"type":"equity","tradingsymbol":"INFY","var":1498,"leverage":1,"charges":{"brokerage":0.01,"total":1.79255122},"total":1498}]}"""))
        val question = org.json.JSONArray(Kite.costQuestion("INFY", true, 2, 1500.0, listOf("CNC", "MIS")))
        assertEquals(listOf("CNC", "MIS"), List(question.length()) { question.getJSONObject(it).getString("product") })
    }

    @Test
    fun `alerts are read, and one is written the way Zerodha reads it`() {
        val list = Kite.alerts("""{"data":[
            {"type":"simple","uuid":"550e","name":"NIFTY 50","status":"enabled","lhs_attribute":"LastTradedPrice","lhs_exchange":"INDICES","lhs_tradingsymbol":"NIFTY 50","operator":">=","rhs_type":"constant","rhs_constant":27000,"alert_count":0},
            {"type":"ato","uuid":"e888","status":"disabled","lhs_attribute":"LastTradedPrice","operator":"<=","rhs_type":"constant","rhs_constant":1}]}""")
        assertEquals(listOf(KiteAlert("550e", "NIFTY 50", true, 27000.0, true, 0)), list)
        val form = Kite.alertForm("MRF", false, 12345678.5)
        assertEquals("<=", form["operator"])
        assertEquals("no 1.2E7", "12345678.5", form["rhs_constant"])
    }

    @Test
    fun `history bars carry their time in India`() {
        val bars = Kite.candles("""{"data":{"candles":[["2019-12-04T09:16:00+0530",12001,12003,11998.25,12001,105750,13667775],["2019-12-04T09:15:00+0530",12009.9,12019.35,12001.25,12001.5,163275],["bad",1,2,3,4,5]]}}""")
        assertEquals(listOf(12001.5, 12001.0), bars.map { it.close })
        assertEquals("2019-12-04T03:45:00Z", java.time.Instant.ofEpochMilli(bars[0].openTimeMillis).toString())
        assertTrue(Kite.candles("""{"status":"error"}""").isEmpty())
    }

    @Test
    fun `a quote becomes the app's quote, live unless the share has not traded today`() {
        val q = Kite.quotes(
            """{"data":{"NSE:BEL":{"last_price":412.5,"average_price":409.0,"volume":3000,"last_trade_time":"2026-01-20 11:00:00",
            "ohlc":{"open":405,"high":415,"low":404,"close":400}},"NSE:DEAD":{"last_price":10,"average_price":0,"volume":0,"last_trade_time":"2026-01-02 15:00:00"}}}""",
        )
        val now = java.time.ZonedDateTime.of(2026, 1, 20, 15, 45, 0, 0, java.time.ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()
        val bel = Kite.live("BEL", q.getValue("NSE:BEL"), averageDailyVolume = 1000.0, nowMillis = now)
        assertEquals(now, bel.timestampMillis!!)
        assertEquals(listOf(412.5, 400.0, 409.0, 405.0, 415.0, 404.0), listOf(bel.ltp, bel.previousClose, bel.vwap, bel.dayOpen, bel.dayHigh, bel.dayLow))
        assertEquals(3000L, bel.volume!!)
        assertEquals(3.0, bel.relativeVolume!!, 1e-9)
        val dead = Kite.live("DEAD", q.getValue("NSE:DEAD"), averageDailyVolume = null, nowMillis = now)
        assertTrue(dead.isStale(now))
        assertNull(dead.vwap)
        assertNull(dead.volume)
    }
}
