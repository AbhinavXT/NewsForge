package com.abhinavxt.newsforge.core.strategy

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import com.abhinavxt.newsforge.core.quote.Candle

/** A strategy with its settings, checked every evening. */
data class Watched(val strategy: Strategy, val params: List<Double>) {
    val key: String get() = "${strategy.name}:${params.joinToString(",")}"
    val title: String get() = strategy.title(params)

    companion object {
        fun encode(list: List<Watched>): String = list.joinToString(";") { it.key }

        fun decode(raw: String?): List<Watched> = raw.orEmpty().split(';').mapNotNull { part ->
            val strategy = Strategy.entries.firstOrNull { it.name == part.substringBefore(':') } ?: return@mapNotNull null
            val params = part.substringAfter(':', "").split(',').mapNotNull(String::toDoubleOrNull)
            if (params.size == strategy.params.size && strategy.problem(params) == null) Watched(strategy, params) else null
        }
    }
}

/** A strategy that changed its mind about a stock at the last close. */
data class Flip(val symbol: String, val watched: Watched, val buy: Boolean, val close: Double) {
    val line: String get() = "$symbol · ${if (buy) "buy" else "sell"} · ${watched.strategy.label} at ₹%,.2f".format(java.util.Locale.US, close)

    companion object {
        /** @return the state to remember, and the flips. A stock seen for the first time sets its state without a flip. */
        fun check(watched: List<Watched>, series: Map<String, List<Candle>>, before: Map<String, Boolean>): Pair<Map<String, Boolean>, List<Flip>> {
            // A stock whose prices did not arrive today keeps its old answer, so the flip is told when they do.
            val kept = watched.map { it.key }.toSet()
            val now = HashMap(before.filterKeys { it.substringAfter('|') in kept })
            val flips = ArrayList<Flip>()
            for (w in watched) for ((symbol, bars) in series) {
                val key = "$symbol|${w.key}"
                if (bars.size < 60) continue
                val holds = w.strategy.positions(bars, w.params).last()
                now[key] = holds
                if (before[key]?.let { it != holds } == true) flips += Flip(symbol, w, holds, bars.last().close)
            }
            return now to flips
        }

        /** [states] with [symbol]'s worked out again from [bars], which end at the close they were last judged on. */
        fun rebased(states: Map<String, Boolean>, watched: List<Watched>, symbol: String, bars: List<Candle>): Map<String, Boolean> {
            val out = HashMap(states)
            for (w in watched) {
                val key = "$symbol|${w.key}"
                if (key !in states) continue
                if (bars.size < 60) out.remove(key) else out[key] = w.strategy.positions(bars, w.params).last()
            }
            return out
        }

        fun encode(states: Map<String, Boolean>): String = states.entries.joinToString("\n") { "${it.key}\t${if (it.value) 1 else 0}" }

        /** By "symbol|strategy"; where a share is there under both its names, the new one's state is kept. */
        fun decode(raw: String?): Map<String, Boolean> = SymbolRenames.unshadowed(
            raw.orEmpty().lineSequence().filter { '\t' in it }.map {
                val key = it.substringBefore('\t')
                val symbol = key.substringBefore('|')
                val now = SymbolRenames.current(symbol) + key.substring(symbol.length)
                SymbolRenames.isOld(symbol) to (now to (it.substringAfter('\t') == "1"))
            }.toList(),
        ) { it.first }.toMap()
    }
}
