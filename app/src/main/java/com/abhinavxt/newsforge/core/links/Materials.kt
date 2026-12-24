package com.abhinavxt.newsforge.core.links

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs
import kotlin.math.sqrt

/** Something a company buys or sells whose price is set outside it. [code] is CNBC's, null when no free feed carries it. */
enum class Material(val label: String, val code: String?) {
    CRUDE("Crude oil (Brent)", "@LCO.1"),
    GAS("Natural gas (US)", "@NG.1"),
    COPPER("Copper", "@HG.1"),
    STEEL("Steel (US HRC)", "@HRC.1"),
    IRON_ORE("Iron ore", "@TIO.1"),
    GOLD("Gold", "@GC.1"),
    SILVER("Silver", "@SI.1"),
    COTTON("Cotton", "@CT.1"),
    SUGAR("Sugar", "@SB.1"),
    WHEAT("Wheat", "@W.1"),
    CORN("Corn", "@C.1"),
    EDIBLE_OIL("Edible oil (soyoil)", "@BO.1"),
    COCOA("Cocoa", "@CC.1"),
    COFFEE("Coffee", "@KC.1"),
    DOLLAR("Dollar in rupees", "INR="),
    ALUMINIUM("Aluminium", null),
    ZINC("Zinc", null),
    COAL("Coal and petcoke", null),
    RUBBER("Natural rubber", null),
    TITANIUM_DIOXIDE("Titanium dioxide", null),
    CEMENT("Cement", null),
}

/** Which way a rise in the price should push profit, before measuring anything. */
enum class Role(val label: String) {
    COST("Buys it: a rise squeezes margins"),
    EARNS("Earns from it: a rise helps"),
    MIXED("Cuts both ways"),
}

data class MaterialUse(val material: Material, val role: Role, val why: String)

/**
 * What a company uses and sells, from its industry.
 *
 * Judged by industry because no free source publishes a bill of materials per company. The
 * percentages are press and brokerage estimates for the industry, not one company's accounts.
 */
object Materials {

    private class Rule(pattern: String, val uses: List<MaterialUse>) {
        val pattern = Regex(pattern, RegexOption.IGNORE_CASE)
    }

    private fun cost(m: Material, why: String) = MaterialUse(m, Role.COST, why)
    private fun earns(m: Material, why: String) = MaterialUse(m, Role.EARNS, why)
    private fun mixed(m: Material, why: String) = MaterialUse(m, Role.MIXED, why)

    private val GOLD_LOANS = listOf(earns(Material.GOLD, "Loans are backed by gold: a higher price lets it lend more on the same jewellery"))

    /** Companies their industry label describes badly. */
    private val BY_SYMBOL: Map<String, List<MaterialUse>> = mapOf(
        "MUTHOOTFIN" to GOLD_LOANS,
        "MANAPPURAM" to GOLD_LOANS,
        "NMDC" to listOf(earns(Material.IRON_ORE, "Iron ore is what it mines and sells"), mixed(Material.STEEL, "Its customers are steel mills")),
        "HINDZINC" to listOf(earns(Material.ZINC, "Its main product"), earns(Material.SILVER, "A large by-product of its zinc and lead"), cost(Material.COAL, "Runs its smelters")),
    )

    /** First match wins, so the specific industries sit above the general ones. */
    private val RULES = listOf(
        // Sellers of other people's goods, and labels a word below would catch by accident.
        Rule("^trading - (?!gas)|^dealers|^telecom|^tv |retail", emptyList()),
        Rule(
            "paint",
            listOf(
                cost(Material.CRUDE, "Solvents, monomers and resins come from crude: about 35–45% of input costs by press estimates"),
                cost(Material.TITANIUM_DIOXIDE, "The white pigment in paint, mostly imported"),
                cost(Material.DOLLAR, "Imported inputs are paid for in dollars"),
            ),
        ),
        Rule(
            "tyre|rubber",
            listOf(
                cost(Material.RUBBER, "The largest single input to a tyre"),
                cost(Material.CRUDE, "Synthetic rubber and carbon black are made from it"),
                cost(Material.STEEL, "Steel cord and bead wire"),
            ),
        ),
        Rule(
            "airline",
            listOf(
                cost(Material.CRUDE, "Jet fuel is about 35–40% of an Indian airline's operating costs by press estimates"),
                cost(Material.DOLLAR, "Aircraft leases and maintenance are paid in dollars"),
            ),
        ),
        Rule("refiner", listOf(mixed(Material.CRUDE, "Both the input and what sets product prices; the refining margin and pump prices decide"), mixed(Material.DOLLAR, "Buys crude and prices fuel in dollars"))),
        Rule("oil exploration|offshore|oil equipment", listOf(earns(Material.CRUDE, "Sells it, or serves those who drill for it"), earns(Material.GAS, "Gas is produced alongside the oil"))),
        Rule("gas transmission|lng|cng|png|trading - gas", listOf(cost(Material.GAS, "Buys gas and resells it; the US price is a loose guide to LNG"), cost(Material.CRUDE, "Many LNG contracts are priced off crude"))),
        Rule("alumin", listOf(earns(Material.ALUMINIUM, "Its main product"), cost(Material.COAL, "Smelting runs on power, mostly from coal"))),
        Rule("copper", listOf(earns(Material.COPPER, "Its main product"))),
        Rule("diversified metals", listOf(earns(Material.ALUMINIUM, "A main product"), earns(Material.ZINC, "A main product"), earns(Material.COPPER, "Moves with the wider metals cycle"), earns(Material.CRUDE, "Where it also produces oil"))),
        Rule(
            "iron|steel|ferro|sponge",
            listOf(
                earns(Material.STEEL, "What it sells; the US price is a guide to the global cycle, not the Indian price"),
                cost(Material.IRON_ORE, "The main input, unless it owns mines"),
                cost(Material.COAL, "Coking coal feeds the blast furnace, mostly imported"),
            ),
        ),
        Rule("coal", listOf(earns(Material.COAL, "What it mines and sells"), cost(Material.CRUDE, "Diesel for mining machines"))),
        Rule("cement", listOf(cost(Material.COAL, "Fires the kiln"), cost(Material.CRUDE, "Petcoke, diesel freight and packing bags follow it"))),
        Rule("power|electric utilit", listOf(cost(Material.COAL, "Fuel for thermal plants, often passed through to buyers"), cost(Material.COPPER, "Generators, cables and transformers"))),
        Rule("cable", listOf(cost(Material.COPPER, "The conductor: most of a wire's cost"), cost(Material.ALUMINIUM, "The conductor in power cables"), cost(Material.CRUDE, "PVC insulation"))),
        Rule(
            "passenger car|wheeler|commercial vehicle|tractor|auto component|automobile",
            listOf(
                cost(Material.STEEL, "Body panels, chassis and forgings"),
                cost(Material.ALUMINIUM, "Engines, wheels and castings"),
                cost(Material.COPPER, "Wiring and motors, more so in electric vehicles"),
                mixed(Material.CRUDE, "Raises plastic costs and the price of driving"),
            ),
        ),
        Rule("appliance|consumer electronics", listOf(cost(Material.COPPER, "Compressors, motors and coils"), cost(Material.STEEL, "Cabinets and panels"), cost(Material.CRUDE, "Plastic parts"), cost(Material.DOLLAR, "Imported components"))),
        Rule("aerospace|defen[cs]e|ship ?build", listOf(cost(Material.STEEL, "Hulls, vehicles and structures"), cost(Material.ALUMINIUM, "Airframes"), cost(Material.DOLLAR, "Imported electronics and engines"))),
        Rule("electrical|industrial product|engineering|industrial machin", listOf(cost(Material.COPPER, "Windings and busbars"), cost(Material.STEEL, "Cores, frames and enclosures"), cost(Material.DOLLAR, "Imported components"))),
        Rule("construction|infrastructure", listOf(cost(Material.STEEL, "Bars and structures; many contracts pass some of it on"), cost(Material.CEMENT, "Concrete"), cost(Material.CRUDE, "Bitumen and diesel"))),
        Rule("residential|real estate|realty", listOf(cost(Material.STEEL, "Reinforcement bars"), cost(Material.CEMENT, "Concrete"))),
        Rule("edible oil", listOf(mixed(Material.EDIBLE_OIL, "Both its raw material and its product: the spread decides"), cost(Material.DOLLAR, "India imports most of its edible oil"))),
        Rule("sugar", listOf(earns(Material.SUGAR, "What it sells, though Indian prices are partly controlled"), earns(Material.CRUDE, "Supports the case for ethanol"))),
        Rule("tea|coffee", listOf(mixed(Material.COFFEE, "Raw material for a brand, revenue for a grower"))),
        Rule("brewer|distiller", listOf(cost(Material.CORN, "Grain for spirits"), cost(Material.SUGAR, "Molasses-based alcohol follows it"))),
        Rule("cigarette|tobacco|^diversified fmcg", listOf(cost(Material.WHEAT, "Flour, in the foods business"), cost(Material.EDIBLE_OIL, "Foods and soaps"))),
        Rule("food|dairy|bakery", listOf(cost(Material.WHEAT, "Flour"), cost(Material.EDIBLE_OIL, "Frying and baking fat; a stand-in for palm oil"), cost(Material.SUGAR, "Sweetener"), cost(Material.COCOA, "Chocolate"), cost(Material.CRUDE, "Plastic packaging"))),
        Rule("personal care|household product|fmcg", listOf(cost(Material.EDIBLE_OIL, "Soap is made from palm oil, which moves with soyoil"), cost(Material.CRUDE, "Detergent chemicals and plastic packaging"))),
        Rule("textile|garment|apparel|yarn", listOf(cost(Material.COTTON, "The main fibre"), earns(Material.DOLLAR, "Exports are paid in dollars"))),
        Rule("\\bgem|jewel|watch", listOf(mixed(Material.GOLD, "Lifts the value of each sale but puts buyers off"), mixed(Material.SILVER, "Same, for silver jewellery"))),
        Rule("pharma|biotech", listOf(earns(Material.DOLLAR, "Exports, largely to the US, are paid in dollars"), cost(Material.CRUDE, "Solvents and chemical intermediates"))),
        Rule("fertili", listOf(cost(Material.GAS, "The feedstock for urea; the US price is a loose guide"), cost(Material.DOLLAR, "Imported phosphate and potash"))),
        Rule("chemical|plastic|adhesive|packag|carbon", listOf(cost(Material.CRUDE, "Most feedstocks are made from it"), cost(Material.GAS, "Fuel and feedstock"), mixed(Material.DOLLAR, "Imports inputs, exports products"))),
        Rule("software|it enabled|it services|computers", listOf(earns(Material.DOLLAR, "Its raw material is people paid in rupees; clients pay in dollars"))),
    )

    /** Industries with no material worth naming: their input is money. */
    private val FINANCIAL = Regex("bank|financ|insur|asset management|stockbrok|exchange|depositor|capital market", RegexOption.IGNORE_CASE)

    fun isFinancial(vararg industries: String?): Boolean = industries.filterNotNull().any(FINANCIAL::containsMatchIn)

    /** @param industries the narrowest label first; the first that a rule knows decides. */
    fun usedBy(symbol: String, vararg industries: String?): List<MaterialUse> {
        BY_SYMBOL[symbol]?.let { return it }
        for (label in industries.filterNotNull()) {
            RULES.firstOrNull { it.pattern.containsMatchIn(label) }?.let { return it.uses }
        }
        return emptyList()
    }
}

/**
 * How the stock has moved with a material, measured week by week after taking the Nifty out.
 *
 * @param beta per cent the stock beat the Nifty by, per one per cent on the material.
 */
data class Sensitivity(val beta: Double, val correlation: Double, val tStat: Double, val weeks: Int, val materialYear: Double?) {
    /** |t| of two or more: unlikely to be chance taken alone. */
    val clear: Boolean get() = abs(tStat) >= 2.0

    /** What has gone with a 10% rise in the material. */
    val perTenPercent: Double get() = beta * 10

    companion object {
        const val MIN_WEEKS = 40

        /**
         * Weekly, because New York settles after Mumbai has shut: on daily closes the two
         * would always be a session out of step.
         */
        fun of(stock: Map<LocalDate, Double>, nifty: Map<LocalDate, Double>, material: Map<LocalDate, Double>): Sensitivity? {
            val s = weekly(stock)
            val n = weekly(nifty)
            val m = weekly(material)
            val pairs = m.keys.mapNotNull { week ->
                val before = week.minusWeeks(1)
                val x = change(m[before], m[week]) ?: return@mapNotNull null
                val y = change(s[before], s[week]) ?: return@mapNotNull null
                val market = change(n[before], n[week]) ?: return@mapNotNull null
                x to y - market
            }
            if (pairs.size < MIN_WEEKS) return null
            val mx = pairs.map { it.first }.average()
            val my = pairs.map { it.second }.average()
            val sxx = pairs.sumOf { (x, _) -> (x - mx) * (x - mx) }
            val syy = pairs.sumOf { (_, y) -> (y - my) * (y - my) }
            val sxy = pairs.sumOf { (x, y) -> (x - mx) * (y - my) }
            if (sxx < 1e-9 || syy < 1e-9) return null
            val r = sxy / sqrt(sxx * syy)
            val t = r * sqrt((pairs.size - 2) / (1 - r * r).coerceAtLeast(1e-9))
            val last = material.keys.max()
            val yearAgo = material.keys.filter { it <= last.minusYears(1) }.maxOrNull()
            return Sensitivity(sxy / sxx, r, t, pairs.size, yearAgo?.let { change(material[it], material[last]) })
        }

        private fun weekly(closes: Map<LocalDate, Double>): Map<LocalDate, Double> =
            closes.entries.sortedBy { it.key }
                .associate { (day, close) -> day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) to close }

        private fun change(from: Double?, to: Double?): Double? =
            if (from == null || to == null || from <= 0) null else (to - from) / from * 100
    }
}

fun List<Candle>.closesByDay(): Map<LocalDate, Double> =
    associate { Instant.ofEpochMilli(it.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate() to it.close }
