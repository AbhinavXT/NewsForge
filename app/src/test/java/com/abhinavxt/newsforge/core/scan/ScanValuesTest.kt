package com.abhinavxt.newsforge.core.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanValuesTest {

    private fun read(text: String): Formula.Operand =
        (Formula.parse("$text > 0") as? Formula.Parsed.Ok ?: error("$text: ${Formula.parse(text)}")).conditions.single().left

    @Test
    fun `every word is offered or text only`() {
        val words = Formula.Series.entries.map { it.word } + Formula.Fact.entries.map { it.word } + CompanyLine.entries.map { it.word }
        assertEquals(words.toSet(), ScanValues.all.map { it.word }.toSet() + ScanValues.TEXT_ONLY)
        assertEquals(ScanValues.all.size, ScanValues.all.map { it.word }.toSet().size)
    }

    @Test
    fun `labels are unique and a word means the same wherever it is declared`() {
        assertEquals(ScanValues.all.size, ScanValues.all.map { it.label }.toSet().size)
        for (line in CompanyLine.entries) {
            val fact = Formula.Fact.of(line.word) ?: continue
            assertEquals(Triple(line.label, line.group, line.unit), Triple(fact.label, fact.group, fact.unit))
        }
    }

    @Test
    fun `every offered figure parses and prints back the same`() {
        for (value in ScanValues.all) {
            for (variant in value.variants) {
                assertEquals(value.word, variant.counts.isEmpty(), variant.defaultCount == null)
                if (variant.defaultCount != null) assertTrue(value.word, variant.defaultCount in variant.counts)
                val counts: List<Int?> = variant.counts.ifEmpty { listOf(null) }
                val periods: List<Int?> = value.periods.ifEmpty { listOf(null) }
                // Each count with the usual period, then each period with the usual count.
                for (operand in counts.map { value.operand(variant, it) } + periods.map { value.operand(variant, period = it) }) {
                    val text = Formula.format(operand)
                    assertEquals(text, operand, read(text))
                }
            }
        }
    }

    @Test
    fun `offered counts follow the page and the parser`() {
        fun counts(word: String, step: ValueStep, function: LineFunction) =
            ScanValues.of(word)!!.variants.single { it.step == step && it.function == function }.counts
        assertEquals(listOf(3, 5, 10), counts("roe", ValueStep.YEAR, LineFunction.AVERAGE))
        assertEquals((1..12).toList(), counts("roce", ValueStep.YEAR, LineFunction.AVERAGE))
        assertEquals((1..11).toList(), counts("sales", ValueStep.YEAR, LineFunction.GROWTH))
        assertEquals((1..12).toList(), counts("sales", ValueStep.QUARTER, LineFunction.GROWTH))
        assertEquals(20, ScanValues.of("delivery")!!.periods.last())
        assertEquals(listOf(1, 3, 5, 10), ScanValues.of("cagr")!!.periods.sorted())
    }

    @Test
    fun `names are plain, maths and streaks included`() {
        for ((text, name) in listOf(
            "avg(roce, 7)" to "Average ROCE over 7 years",
            "rsi(14)" to "RSI (14 days)",
            "mcap" to "Market value",
            "ago(debt, 3)" to "Debt 3 years ago",
            "growth(quarterly(sales), 4)" to "Quarterly sales growth over 4 quarters",
            "ago(quarterly(fii), 1)" to "FII holding 1 quarter ago",
            "weekly(rsi(14))" to "Weekly RSI (14 weeks)",
            "2 * avg(volume, 50)" to "2 * avg(volume, 50)",
            "avg(volume, 50)" to "Average volume over 50 days",
            "1.02 * ema(21)" to "1.02 × Exponential average (21 days)",
            "streak(close > open)" to "Days in a row of close > open",
            "avwap(20260115)" to "Average price since 2026-01-15",
            "(dayhigh - daylow) / close" to "(dayhigh - daylow) / close",
        )) assertEquals(text, name, ScanValues.name(read(text)))
    }

    @Test
    fun `search puts the right figure first`() {
        for ((query, formula) in listOf(
            "average roce 7" to "avg(roce, 7)",
            "debt 3 years ago" to "ago(debt, 3)",
            "sales growth 10" to "growth(sales, 10)",
            "sales growth" to "salesgrowth",
            "52 week high" to "from52h",
            "PE" to "pe",
            "P/E" to "pe",
            "price to earnings" to "pe",
            "FII" to "quarterly(fii)",
            "market cap" to "mcap",
            "m-cap" to "mcap",
            "volume" to "volume",
            "rsi 7" to "rsi(7)",
            "200 day moving average" to "sma(200)",
            "weekly rsi" to "weekly(rsi(14))",
            "roc" to "roce",
        )) assertEquals(query, formula, Formula.format(ScanValues.search(query).first().operand))
        assertTrue(ScanValues.search("zzz").isEmpty())
        assertEquals(ScanValues.all.size, ScanValues.search(" ").size)
    }
}
