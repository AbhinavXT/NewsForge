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
        blocks.flatMap { name -> root.optJSONObject(name)?.optJSONArray("data")?.let { toRows(it) }.orEmpty() }
    } catch (e: JSONException) {
        emptyList()
    }
}
