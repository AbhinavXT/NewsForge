package com.abhinavxt.newsforge.core.rollup

import com.abhinavxt.newsforge.core.tag.Sector

/** A rectangle in the unit square: x, y, width and height all between 0 and 1. */
data class Rect01(val x: Double, val y: Double, val w: Double, val h: Double)

/** One stock on the map: area by free-float value, colour by today's move. */
data class HeatTile(
    val symbol: String,
    val name: String,
    val changePercent: Double,
    /** Free-float market cap, rupees. The tile's area. */
    val weight: Double,
    val price: Double?,
    val sector: Sector?,
)

/** A sector's block on the map, its stocks laid out inside it. */
data class HeatGroup(
    val label: String,
    val sector: Sector?,
    /** Weighted by free float, so the block's colour is the move of the money in it. */
    val changePercent: Double,
    val rect: Rect01,
    val tiles: List<Pair<HeatTile, Rect01>>,
)

object Heatmap {

    /**
     * Index constituents from NSE's `getIndicesData` rows: `symbol`, `pChange`, `ffmc`,
     * `lastPrice`, `companyName`. The index's own row (`priority` 1) is left out.
     */
    fun tiles(rows: List<Map<String, String?>>, sectorOf: (String) -> Sector?): List<HeatTile> =
        rows.mapNotNull { row ->
            if (row["priority"]?.trim() == "1") return@mapNotNull null
            val symbol = row["symbol"]?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
            val change = num(row["pChange"]) ?: return@mapNotNull null
            val weight = num(row["ffmc"])?.takeIf { it > 0 } ?: return@mapNotNull null
            HeatTile(
                symbol = symbol,
                name = row["companyName"]?.trim().orEmpty().ifEmpty { symbol },
                changePercent = change,
                weight = weight,
                price = num(row["lastPrice"]),
                sector = sectorOf(symbol),
            )
        }

    /**
     * Sectors as blocks, stocks as tiles inside them, both by area.
     *
     * @param grouped false lays every tile out flat, for a short list where sector blocks
     *   would each hold one or two names.
     * @param aspect the drawing area's width over its height, so the squares come out
     *   square on screen rather than in the unit square.
     */
    fun layout(tiles: List<HeatTile>, grouped: Boolean, aspect: Double = 1.0): List<HeatGroup> {
        if (tiles.isEmpty()) return emptyList()
        if (!grouped) {
            val rects = Treemap.squarify(tiles.map { it.weight }, Rect01(0.0, 0.0, 1.0, 1.0), aspect)
            return listOf(HeatGroup("All", null, weighted(tiles), Rect01(0.0, 0.0, 1.0, 1.0), tiles.zip(rects)))
        }
        val groups = tiles.groupBy { it.sector }
            .map { (sector, list) -> (sector?.label ?: "Other") to (sector to list.sortedByDescending { it.weight }) }
            .sortedByDescending { (_, v) -> v.second.sumOf { it.weight } }
        val blocks = Treemap.squarify(groups.map { (_, v) -> v.second.sumOf { it.weight } }, Rect01(0.0, 0.0, 1.0, 1.0), aspect)
        return groups.zip(blocks).map { (group, block) ->
            val (label, pair) = group
            val (sector, list) = pair
            val inner = Treemap.squarify(list.map { it.weight }, block, aspect)
            HeatGroup(label, sector, weighted(list), block, list.zip(inner))
        }
    }

    fun weighted(tiles: List<HeatTile>): Double {
        val total = tiles.sumOf { it.weight }
        return if (total <= 0) 0.0 else tiles.sumOf { it.changePercent * it.weight } / total
    }

    private fun num(raw: String?): Double? =
        raw?.trim()?.replace(",", "")?.toDoubleOrNull()?.takeIf { it.isFinite() }
}

/**
 * Squarified treemap (Bruls, Huizing and van Wijk, 2000).
 *
 * Lays rectangles in rows along the shorter side of what is left, adding to a row while
 * that keeps its worst aspect ratio from getting worse. The result reads as squares, which
 * is what lets two tiles' areas be compared by eye.
 */
object Treemap {

    /**
     * @param weights in any order; the rectangles come back in the same order.
     * @param aspect screen width over height of the area [bounds] maps onto.
     */
    fun squarify(weights: List<Double>, bounds: Rect01, aspect: Double = 1.0): List<Rect01> {
        if (weights.isEmpty()) return emptyList()
        val total = weights.sum().takeIf { it > 0 } ?: return weights.map { Rect01(bounds.x, bounds.y, 0.0, 0.0) }
        // Work in screen proportions so "square" means square when drawn.
        val sx = aspect
        val area = bounds.w * sx * bounds.h
        val order = weights.indices.sortedByDescending { weights[it] }
        val scaled = order.map { weights[it] / total * area }
        val out = arrayOfNulls<Rect01>(weights.size)

        var x = bounds.x * sx
        var y = bounds.y
        var w = bounds.w * sx
        var h = bounds.h
        var i = 0
        while (i < scaled.size) {
            val side = minOf(w, h)
            var end = i + 1
            while (end < scaled.size && worst(scaled.subList(i, end + 1), side) <= worst(scaled.subList(i, end), side)) end++
            val row = scaled.subList(i, end)
            val rowArea = row.sum()
            if (w >= h) {
                // A column on the left, stacked top to bottom.
                val colW = if (h > 0) rowArea / h else 0.0
                var cy = y
                for ((k, a) in row.withIndex()) {
                    val rh = if (colW > 0) a / colW else 0.0
                    out[order[i + k]] = Rect01(x / sx, cy, colW / sx, rh)
                    cy += rh
                }
                x += colW
                w -= colW
            } else {
                val rowH = if (w > 0) rowArea / w else 0.0
                var cx = x
                for ((k, a) in row.withIndex()) {
                    val rw = if (rowH > 0) a / rowH else 0.0
                    out[order[i + k]] = Rect01(cx / sx, y, rw / sx, rowH)
                    cx += rw
                }
                y += rowH
                h -= rowH
            }
            i = end
        }
        return out.map { it ?: Rect01(bounds.x, bounds.y, 0.0, 0.0) }
    }

    private fun worst(row: List<Double>, side: Double): Double {
        val s = row.sum()
        if (s <= 0 || side <= 0) return Double.MAX_VALUE
        val max = row.max()
        val min = row.min()
        val s2 = side * side
        return maxOf(s2 * max / (s * s), (s * s) / (s2 * min))
    }
}
