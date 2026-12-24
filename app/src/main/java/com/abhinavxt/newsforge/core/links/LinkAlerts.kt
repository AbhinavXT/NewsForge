package com.abhinavxt.newsforge.core.links

import com.abhinavxt.newsforge.core.model.Category
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/** What is remembered of a followed company's web between syncs: enough to know what news elsewhere touches it. */
data class StockLinks(
    val symbol: String,
    val atMillis: Long,
    val materials: List<MaterialTie>,
    /** Listed partners, and the way the money runs. */
    val partners: Map<String, DealKind>,
)

/** [perTen] is the measured move for a 10% rise, only when the link is clear. */
data class MaterialTie(val material: Material, val role: Role, val perTen: Double?)

/** A material's five-session move that is large for that material. */
data class MaterialMove(val material: Material, val percent: Double)

object LinkAlerts {
    private const val SESSIONS = 5
    private const val MIN_HISTORY = 100
    private const val MIN_PERCENT = 1.0

    /** News about a partner that can reach the followed company. */
    val PARTNER_NEWS = setOf(Category.ORDER_WIN, Category.MERGER, Category.RESULTS, Category.REGULATORY)

    fun of(web: StockWeb, atMillis: Long) = StockLinks(
        web.symbol, atMillis,
        web.materials.map { MaterialTie(it.use.material, it.use.role, it.measured?.takeIf { m -> m.clear }?.perTenPercent) },
        web.partners.filter { it.symbol != null }.associate { it.symbol!! to it.deals.first().kind },
    )

    /**
     * The last five sessions against the usual five: two standard deviations, so gas has to
     * move far more than the rupee does. Null when it is ordinary, or the prices are old.
     */
    fun move(material: Material, closes: Map<LocalDate, Double>, today: LocalDate): MaterialMove? {
        val rows = closes.entries.sortedBy { it.key }
        if (rows.size < MIN_HISTORY || rows.last().key < today.minusDays(5)) return null
        val moves = (SESSIONS until rows.size).map { i -> (rows[i].value / rows[i - SESSIONS].value - 1) * 100 }
        val usual = moves.dropLast(1)
        val mean = usual.average()
        val spread = sqrt(usual.sumOf { (it - mean) * (it - mean) } / usual.size)
        val now = moves.last()
        return if (abs(now - mean) >= 2 * spread && abs(now) >= MIN_PERCENT) MaterialMove(material, now) else null
    }

    /** Title, detail and the first stock touched; null when nothing followed uses it. */
    fun material(move: MaterialMove, links: List<StockLinks>): Triple<String, String, String>? {
        val touched = links.mapNotNull { l -> l.materials.firstOrNull { it.material == move.material }?.let { l.symbol to it } }
            // The measured ones first: they are the reason to look.
            .sortedByDescending { abs(it.second.perTen ?: 0.0) }
        if (touched.isEmpty()) return null
        fun names(role: Role) = touched.filter { it.second.role == role }.map { it.first }.takeIf { it.isNotEmpty() }
            ?.let { it.take(5).joinToString(", ") + if (it.size > 5) " and ${it.size - 5} more" else "" }
        val up = move.percent > 0
        val lines = listOfNotNull(
            names(Role.COST)?.let { "${if (up) "Costs more for" else "Cheaper for"} $it." },
            names(Role.EARNS)?.let { "${if (up) "Helps" else "Hurts"} $it, which sell${if (it.contains(',')) "" else "s"} it." },
            names(Role.MIXED)?.let { "Cuts both ways for $it." },
            touched.first().takeIf { it.second.perTen != null }?.let { (symbol, tie) ->
                String.format(Locale.US, "A 10%% rise has gone with %s moving %+.1f%% against the Nifty.", symbol, tie.perTen)
            },
        )
        val name = move.material.label.substringBefore(" (")
        return Triple(String.format(Locale.US, "%s %s %.1f%% in a week", name, if (up) "up" else "down", abs(move.percent)), lines.joinToString(" "), touched.first().first)
    }

    /** Why news about [partner] matters to a followed company, or null when it does not. */
    fun partner(partner: String, links: List<StockLinks>): String? {
        val tied = links.mapNotNull { l -> l.partners[partner]?.let { l.symbol to it } }.takeIf { it.isNotEmpty() } ?: return null
        return tied.take(3).joinToString(". ") { (symbol, kind) ->
            when (kind) {
                DealKind.ORDER -> "$partner has given orders to $symbol"
                DealKind.PURCHASE -> "$partner supplies $symbol"
                else -> "$partner has done a deal with $symbol"
            }
        } + ", which you follow."
    }

    fun encode(links: List<StockLinks>): String = links.joinToString("\n") { l ->
        listOf(
            l.symbol, l.atMillis,
            l.materials.joinToString(",") { "${it.material.name}:${it.role.name}:${it.perTen ?: ""}" },
            l.partners.entries.joinToString(",") { "${it.key}:${it.value.name}" },
        ).joinToString("|")
    }

    fun decode(raw: String?): List<StockLinks> = raw.orEmpty().lines().mapNotNull { line ->
        val f = line.split('|')
        if (f.size != 4) return@mapNotNull null
        StockLinks(
            f[0], f[1].toLongOrNull() ?: return@mapNotNull null,
            f[2].split(',').mapNotNull { part ->
                val p = part.split(':')
                val material = Material.entries.firstOrNull { it.name == p[0] } ?: return@mapNotNull null
                MaterialTie(material, Role.entries.firstOrNull { it.name == p.getOrNull(1) } ?: return@mapNotNull null, p.getOrNull(2)?.toDoubleOrNull())
            },
            f[3].split(',').mapNotNull { part ->
                DealKind.entries.firstOrNull { it.name == part.substringAfter(':') }?.let { part.substringBefore(':') to it }
            }.toMap(),
        )
    }
}
