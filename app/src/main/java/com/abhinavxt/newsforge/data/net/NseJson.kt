package com.abhinavxt.newsforge.data.net

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.feed.FeedParseException
import com.abhinavxt.newsforge.core.feed.NseFilings
import com.abhinavxt.newsforge.core.model.ParsedItem
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Turns an NSE JSON response into the string maps [NseFilings] works on.
 *
 * Kept deliberately thin. All the judgement — which key to prefer, what counts as
 * material, how a filing gets its identity — lives in `NseFilings`, which is pure and
 * covered by tests. This file only knows how to walk JSON, which is the part that cannot
 * be exercised without the Android `org.json` on the classpath.
 */
object NseJson {

    /** Keys an NSE payload has been seen to wrap its rows in. */
    private val ENVELOPE_KEYS = listOf("data", "rows", "records", "value")

    /**
     * Decodes to raw rows.
     *
     * Exposed separately because one response feeds two consumers — the article parser
     * and the calendar extractor — and fetching or decoding it twice would be waste.
     */
    fun rows(bytes: ByteArray): List<Map<String, String?>> {
        val text = bytes.toString(Charsets.UTF_8).trim()
        if (text.isEmpty()) throw FeedParseException("Empty response")
        return try {
            rowsOf(text)
        } catch (e: JSONException) {
            throw FeedParseException("Not valid JSON: ${e.message}", e)
        }
    }

    fun parse(kind: FeedKind, bytes: ByteArray): List<ParsedItem> =
        NseFilings.parse(kind, rows(bytes))

    private fun rowsOf(text: String): List<Map<String, String?>> = when (text.first()) {
        '[' -> toRows(JSONArray(text))
        '{' -> rowsOfObject(JSONObject(text), depth = 0)
        // An HTML error page served with a 200 is the usual shape of a blocked request.
        else -> throw FeedParseException("Response is not JSON")
    }

    /**
     * The rows array under one of [ENVELOPE_KEYS], looking one level into a nested object
     * too: NSE's market-watch calls answer `{"data":{"data":[…]}}`.
     */
    private fun rowsOfObject(root: JSONObject, depth: Int): List<Map<String, String?>> {
        ENVELOPE_KEYS.firstOrNull { root.optJSONArray(it) != null }?.let { return toRows(root.getJSONArray(it)) }
        if (depth < 1) {
            for (key in ENVELOPE_KEYS) {
                val inner = root.optJSONObject(key) ?: continue
                return rowsOfObject(inner, depth + 1)
            }
        }
        throw FeedParseException("JSON object with no rows array (looked for ${ENVELOPE_KEYS.joinToString()})")
    }

    private fun toRows(array: JSONArray): List<Map<String, String?>> {
        val rows = ArrayList<Map<String, String?>>(array.length())
        for (i in 0 until array.length()) {
            val row = array.optJSONObject(i) ?: continue
            val map = HashMap<String, String?>(row.length())
            for (key in row.keys()) {
                // Everything is flattened to a string: NseFilings does its own parsing,
                // and NSE mixes types for the same field across responses.
                map[key] = if (row.isNull(key)) null else row.get(key).toString()
            }
            rows.add(map)
        }
        return rows
    }

    /**
     * An option chain, flattened to rows of `strikePrice`, `expiryDate` and `CE.`/`PE.`
     * prefixed leg fields, plus the underlying's value.
     *
     * Reads `records` first and `filtered` after: NSE's v3 endpoint puts the chosen
     * expiry's rows in `records`, the older one put every expiry there.
     */
    fun optionChain(bytes: ByteArray): Pair<List<Map<String, String?>>, Double?> {
        val text = bytes.toString(Charsets.UTF_8).trim()
        if (!text.startsWith("{")) throw FeedParseException("Response is not JSON")
        return try {
            val root = JSONObject(text)
            val block = root.optJSONObject("records")?.takeIf { it.optJSONArray("data")?.length() ?: 0 > 0 }
                ?: root.optJSONObject("filtered")
                ?: throw FeedParseException("Option chain has no records")
            val data = block.optJSONArray("data") ?: JSONArray()
            val rows = ArrayList<Map<String, String?>>(data.length())
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val row = HashMap<String, String?>()
                row["strikePrice"] = item.opt("strikePrice")?.toString()
                row["expiryDate"] = item.optString("expiryDate", item.optString("expiryDates", ""))
                for (leg in listOf("CE", "PE")) {
                    val side = item.optJSONObject(leg) ?: continue
                    for (key in side.keys()) row["$leg.$key"] = if (side.isNull(key)) null else side.get(key).toString()
                    if (row["expiryDate"].isNullOrEmpty()) row["expiryDate"] = side.optString("expiryDate", "")
                }
                rows += row
            }
            val underlying = block.optDouble("underlyingValue", Double.NaN).takeIf { it.isFinite() }
                ?: root.optJSONObject("records")?.optDouble("underlyingValue", Double.NaN)?.takeIf { it.isFinite() }
            rows to underlying
        } catch (e: JSONException) {
            throw FeedParseException("Not valid JSON: ${e.message}", e)
        }
    }

    /** The expiry list from `option-chain-contract-info`, nearest first as NSE sends it. */
    fun expiries(bytes: ByteArray): List<String> = try {
        val root = JSONObject(bytes.toString(Charsets.UTF_8).trim())
        val list = root.optJSONArray("expiryDates") ?: root.optJSONObject("records")?.optJSONArray("expiryDates")
        (0 until (list?.length() ?: 0)).mapNotNull { list?.optString(it)?.takeIf(String::isNotBlank) }
    } catch (e: JSONException) {
        emptyList()
    }

    /** The top-level scalars of a JSON object, as strings: a response's metadata. */
    fun meta(bytes: ByteArray): Map<String, String?> = try {
        val root = JSONObject(bytes.toString(Charsets.UTF_8).trim())
        val out = HashMap<String, String?>()
        for (key in root.keys()) {
            val value = root.opt(key)
            if (value !is JSONObject && value !is JSONArray) out[key] = if (root.isNull(key)) null else value.toString()
        }
        out
    } catch (e: JSONException) {
        emptyMap()
    }

    /** Rows from `{"a":{"data":[…]},"b":{"data":[…]}}`, every named block concatenated. */
    fun rowsUnder(bytes: ByteArray, vararg blocks: String): List<Map<String, String?>> = try {
        val root = JSONObject(bytes.toString(Charsets.UTF_8).trim())
        blocks.flatMap { name -> (root.optJSONArray(name) ?: root.optJSONObject(name)?.optJSONArray("data"))?.let { toRows(it) }.orEmpty() }
    } catch (e: JSONException) {
        emptyList()
    }

    /**
     * The first object of the array under [arrayKey], its nested sections merged into one
     * flat map: the quote page answers `{"equityResponse":[{"metaData":{…},"tradeInfo":{…}}]}`.
     * Top-level scalars of that object are kept too. On a key in two sections the first
     * section's value wins. Arrays are left out but for `secInfo.indexList`, kept as `indexList`, one
     * name to a line: empty for an empty list, absent when there is none.
     */
    fun flattenFirst(bytes: ByteArray, arrayKey: String): Map<String, String?> = try {
        val root = JSONObject(bytes.toString(Charsets.UTF_8).trim())
        val first = root.optJSONArray(arrayKey)?.optJSONObject(0) ?: return emptyMap()
        val out = HashMap<String, String?>()
        for (key in first.keys()) {
            when (val value = first.opt(key)) {
                is JSONObject -> for (inner in value.keys()) {
                    val v = value.opt(inner)
                    if (v !is JSONObject && v !is JSONArray && !out.containsKey(inner)) {
                        out[inner] = if (value.isNull(inner)) null else v.toString()
                    }
                }
                is JSONArray -> Unit
                else -> out.putIfAbsent(key, if (first.isNull(key)) null else value.toString())
            }
        }
        first.optJSONObject("secInfo")?.optJSONArray("indexList")?.let { list ->
            out["indexList"] = (0 until list.length()).joinToString("\n") { list.optString(it) }
        }
        out
    } catch (e: JSONException) {
        emptyMap()
    }

    /**
     * Every scalar in a JSON object, nested objects included, under dotted keys:
     * `{"data":{"circuit":{"upper":72}}}` gives `data.circuit.upper = "72"`. Arrays are
     * skipped; [arrays] reads those.
     */
    fun flatten(bytes: ByteArray): Map<String, String?> = try {
        val out = HashMap<String, String?>()
        fun walk(prefix: String, obj: JSONObject, depth: Int) {
            for (key in obj.keys()) {
                val name = if (prefix.isEmpty()) key else "$prefix.$key"
                when (val value = obj.opt(key)) {
                    is JSONObject -> if (depth < 4) walk(name, value, depth + 1)
                    is JSONArray -> Unit
                    else -> out[name] = if (obj.isNull(key)) null else value.toString()
                }
            }
        }
        walk("", JSONObject(bytes.toString(Charsets.UTF_8).trim()), 0)
        out
    } catch (e: JSONException) {
        emptyMap()
    }

    /**
     * The row arrays named [keys], read from the root or, failing that, from under `data`:
     * NSE's snapshot calls answer `{"data":{"topGainers":[…],"topLoosers":[…]}}`, the
     * active-contracts call puts its arrays at the root.
     */
    fun arrays(bytes: ByteArray, vararg keys: String): Map<String, List<Map<String, String?>>> = try {
        val root = JSONObject(bytes.toString(Charsets.UTF_8).trim())
        val holder = if (keys.any { root.optJSONArray(it) != null }) root else root.optJSONObject("data") ?: root
        keys.associateWith { key -> holder.optJSONArray(key)?.let { toRows(it) }.orEmpty() }
    } catch (e: JSONException) {
        emptyMap()
    }

    /** `{"grapthData":[[millis, price, phase, …], …]}` — NSE's spelling — as points. */
    fun graphPoints(bytes: ByteArray): List<com.abhinavxt.newsforge.core.quote.NseIntradayBars.Point> = try {
        val root = JSONObject(bytes.toString(Charsets.UTF_8).trim())
        val array = root.optJSONArray("grapthData") ?: root.optJSONArray("graphData") ?: JSONArray()
        (0 until array.length()).mapNotNull { i ->
            val point = array.optJSONArray(i) ?: return@mapNotNull null
            val at = point.optLong(0, -1L).takeIf { it > 0 } ?: return@mapNotNull null
            val price = point.optDouble(1, Double.NaN).takeIf { it.isFinite() } ?: return@mapNotNull null
            com.abhinavxt.newsforge.core.quote.NseIntradayBars.Point(at, price, point.optString(2, "").ifEmpty { null })
        }
    } catch (e: JSONException) {
        emptyList()
    }

    /** Gift Nifty's last price and change, and USD/INR, from the home page's cue call. */
    fun overnightCue(bytes: ByteArray): com.abhinavxt.newsforge.core.quote.OvernightCue? = try {
        val data = JSONObject(bytes.toString(Charsets.UTF_8).trim()).optJSONObject("data")
        val gift = data?.optJSONObject("giftNifty")
        val usd = data?.optJSONObject("usdInr")
        if (gift == null && usd == null) {
            null
        } else {
            com.abhinavxt.newsforge.core.quote.OvernightCue(
                giftNifty = gift?.optDouble("lastprice", Double.NaN)?.takeIf { it.isFinite() && it > 0 },
                giftNiftyChangePercent = gift?.optDouble("perchange", Double.NaN)?.takeIf { it.isFinite() },
                usdInr = usd?.optString("ltp")?.toDoubleOrNull(),
                stampedAt = gift?.optString("timestmp")?.takeIf { it.isNotBlank() && it != "null" },
            )
        }
    } catch (e: JSONException) {
        null
    }
}
