package com.abhinavxt.newsforge.core.kite

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.ta.Series
import com.abhinavxt.newsforge.core.ta.StudyContext
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.LocalDate

/** Something held at Zerodha: a delivery holding, or an open position when [product] is set. */
data class KitePosition(val symbol: String, val quantity: Int, val averagePrice: Double, val lastPrice: Double, val product: String? = null, val pnl: Double) {
    val value: Double get() = quantity * lastPrice
}

data class KiteFund(val name: String, val units: Double, val averageNav: Double, val nav: Double) {
    val value: Double get() = units * nav
}

data class KiteSip(val fund: String, val amount: Double, val next: LocalDate?, val frequency: String, val active: Boolean)

/** Where a trailing stop would sit now. */
data class TrailingStop(val price: Double, val belowPercent: Double)

/** Zerodha's Kite Connect formats. Reading only: nothing here places, changes or cancels an order. */
object Kite {

    /** Proof that this app holds the secret, which itself is never sent. */
    fun checksum(apiKey: String, requestToken: String, secret: String): String =
        MessageDigest.getInstance("SHA-256").digest((apiKey + requestToken + secret).toByteArray()).joinToString("") { "%02x".format(it) }

    fun holdings(json: String): List<KitePosition> = rows(JSONObject(json).optJSONArray("data")).mapNotNull { o ->
        // Shares bought yesterday are yours but not yet settled.
        val shares = o.optInt("quantity") + o.optInt("t1_quantity")
        if (shares == 0) null else KitePosition(o.getString("tradingsymbol"), shares, o.optDouble("average_price", 0.0), o.optDouble("last_price", 0.0), pnl = o.optDouble("pnl", 0.0))
    }

    fun positions(json: String): List<KitePosition> = rows(JSONObject(json).optJSONObject("data")?.optJSONArray("net")).mapNotNull { o ->
        if (o.optInt("quantity") == 0) null
        else KitePosition(o.getString("tradingsymbol"), o.getInt("quantity"), o.optDouble("average_price", 0.0), o.optDouble("last_price", 0.0), o.optString("product"), o.optDouble("pnl", 0.0))
    }

    fun funds(json: String): List<KiteFund> = rows(JSONObject(json).optJSONArray("data")).map { o ->
        KiteFund(o.optString("fund"), o.optDouble("quantity", 0.0), o.optDouble("average_price", 0.0), o.optDouble("last_price", 0.0))
    }

    fun sips(json: String): List<KiteSip> = rows(JSONObject(json).optJSONArray("data")).map { o ->
        KiteSip(
            o.optString("fund"), o.optDouble("instalment_amount", 0.0),
            runCatching { LocalDate.parse(o.optString("next_instalment").take(10)) }.getOrNull(),
            o.optString("frequency"), o.optString("status").equals("ACTIVE", ignoreCase = true),
        )
    }.sortedWith(compareBy(nullsLast()) { it.next })

    private fun rows(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull(a::optJSONObject)

    /** Kite's own number for each NSE share, from its public instrument list. */
    fun tokens(csv: String): Map<String, Int> {
        val lines = csv.lineSequence().iterator()
        if (!lines.hasNext()) return emptyMap()
        val header = lines.next().trim().split(',')
        val token = header.indexOf("instrument_token")
        val symbol = header.indexOf("tradingsymbol")
        val type = header.indexOf("instrument_type")
        val segment = header.indexOf("segment")
        if (listOf(token, symbol, type, segment).any { it < 0 }) return emptyMap()
        return lines.asSequence().mapNotNull { line ->
            // Counted from the end past the name, which may hold a comma inside quotes.
            val f = line.trim().split(',')
            val shift = f.size - header.size
            if (shift < 0 || f[type + shift] != "EQ" || f[segment + shift] != "NSE") null else f[token].toIntOrNull()?.let { f[symbol] to it }
        }.toMap()
    }

    fun subscribe(tokens: Collection<Int>): List<String> = JSONArray(tokens).let { list ->
        listOf(JSONObject().put("a", "subscribe").put("v", list), JSONObject().put("a", "mode").put("v", JSONArray().put("quote").put(list))).map(JSONObject::toString)
    }

    /** One message from the live stream: a count, then that many length-prefixed packets, big-endian, prices in paise. */
    fun ticks(message: ByteArray, symbols: Map<Int, String>, nowMillis: Long): List<DeskPayload> {
        // A single byte is only a heartbeat.
        if (message.size < 4) return emptyList()
        val b = ByteBuffer.wrap(message)
        val out = ArrayList<DeskPayload>()
        repeat(b.short.toInt()) {
            if (b.remaining() < 2) return out
            val length = b.short.toInt()
            if (length < 8 || length > b.remaining()) return out
            val at = b.position()
            fun price(offset: Int) = b.getInt(at + offset) / 100.0
            symbols[b.getInt(at)]?.takeIf { length >= 44 }?.let { symbol ->
                out += DeskPayload(
                    symbol = symbol, kind = DeskPayload.KIND_QUOTE, timestampMillis = nowMillis, ltp = price(4), vwap = price(12), volume = b.getInt(at + 16).toLong(),
                    dayOpen = price(28), dayHigh = price(32), dayLow = price(36), previousClose = price(40),
                )
            }
            b.position(at + length)
        }
        return out
    }

    /**
     * Three ATRs under the highest price of the last 22 sessions, never lowered while the trend lasts.
     * A holding's buying dates are not in Kite's answer, so it trails the recent high, not the high since entry.
     */
    fun trailingStop(bars: List<Candle>, last: Double): TrailingStop? {
        if (bars.size < 45 || last <= 0) return null
        val c = StudyContext(bars, intraday = false)
        val high = Series.highest(c.high, 22)
        val atr = Series.rma(c.trueRange(), 22)
        var stop = Double.NaN
        for (i in bars.indices) {
            val raw = high[i] - 3 * atr[i]
            if (raw.isNaN()) continue
            stop = if (!stop.isNaN() && c.close[i - 1] > stop) maxOf(stop, raw) else raw
        }
        return if (stop.isNaN()) null else TrailingStop(stop, (last - stop) / last * 100)
    }
}
