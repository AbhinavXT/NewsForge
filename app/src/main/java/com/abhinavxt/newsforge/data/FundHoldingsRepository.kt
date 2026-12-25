package com.abhinavxt.newsforge.data

import android.content.Context
import com.abhinavxt.newsforge.core.export.Xlsx
import com.abhinavxt.newsforge.core.funds.FundHoldings
import com.abhinavxt.newsforge.core.funds.FundPortfolio
import com.abhinavxt.newsforge.core.funds.FundStake
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Fund holdings sheets the reader brought in, and how much they have in each fund. */
class FundHoldingsRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("fund_holdings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(runCatching { decode(prefs.getString(KEY, null)) }.getOrDefault(emptyMap()))

    /** Each fund with the rupees held in it; 0 until the reader says. */
    val funds: StateFlow<Map<FundPortfolio, Double>> = state.asStateFlow()

    /** The funds in a file: an Excel book may hold one sheet for each scheme. Empty when none could be read. */
    fun read(bytes: ByteArray): Map<String, List<FundStake>> =
        (Xlsx.read(bytes) ?: mapOf("" to com.abhinavxt.newsforge.core.portfolio.Portfolio.csv(bytes.decodeToString())))
            .mapValues { FundHoldings.parse(it.value) }.filterValues { it.isNotEmpty() }

    fun save(name: String, stakes: List<FundStake>) {
        val value = state.value.entries.firstOrNull { it.key.fund == name }?.value ?: 0.0
        write(state.value.filterKeys { it.fund != name } + (FundPortfolio(name, stakes, System.currentTimeMillis()) to value))
    }

    fun setValue(name: String, rupees: Double) = write(state.value.mapValues { (f, v) -> if (f.fund == name) rupees else v })

    fun remove(name: String) = write(state.value.filterKeys { it.fund != name })

    private fun write(next: Map<FundPortfolio, Double>) {
        state.value = next
        prefs.edit().putString(KEY, JSONArray(next.map { (f, v) ->
            JSONObject().put("fund", f.fund).put("at", f.importedAtMillis).put("value", v)
                .put("stakes", JSONArray(f.stakes.map { JSONArray(listOf(it.name, it.isin.orEmpty(), it.percent)) }))
        }).toString()).apply()
    }

    private fun decode(raw: String?): Map<FundPortfolio, Double> {
        val a = JSONArray(raw ?: return emptyMap())
        return (0 until a.length()).associate { i ->
            val o = a.getJSONObject(i)
            val s = o.getJSONArray("stakes")
            FundPortfolio(o.getString("fund"), (0 until s.length()).map { n -> s.getJSONArray(n).let { FundStake(it.getString(0), it.getString(1).ifEmpty { null }, it.getDouble(2)) } }, o.getLong("at")) to o.getDouble("value")
        }
    }

    private companion object { const val KEY = "funds" }
}
