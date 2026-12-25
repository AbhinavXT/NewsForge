package com.abhinavxt.newsforge.core.plan

/** One price of an open trade, to rule across the stock's chart. */
data class ChartMark(val label: String, val price: Double, val kind: Kind) {
    enum class Kind { ENTRY, STOP, TARGET }

    companion object {
        /** The levels of every trade open in [symbol]: logged ones, then paper ones, named as such. */
        fun of(symbol: String, journal: List<JournalEntry>, paper: List<PaperTrade>): List<ChartMark> {
            val logged = journal.filter { it.open && it.symbol.equals(symbol, ignoreCase = true) }.flatMap {
                listOfNotNull(ChartMark("Entry", it.entry, Kind.ENTRY), if (it.hasStop) ChartMark("Stop", it.stop, Kind.STOP) else null)
            }
            val papered = paper.filter { it.open && it.symbol.equals(symbol, ignoreCase = true) }.flatMap { t ->
                listOfNotNull(
                    ChartMark(if (t.pending) "Paper order" else "Paper entry", t.entry, Kind.ENTRY),
                    t.stop?.let { ChartMark("Paper stop", it, Kind.STOP) },
                    t.target?.let { ChartMark("Paper target", it, Kind.TARGET) },
                )
            }
            return (logged + papered).filter { it.price > 0 }.distinct()
        }
    }
}
