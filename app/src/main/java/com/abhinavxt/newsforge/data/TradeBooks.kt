package com.abhinavxt.newsforge.data

/** Everything the reader has recorded about their own trades and stocks, and their chart lines, for the backup file. */
class TradeBooks(
    private val paper: PaperRepository,
    private val scanPaper: PaperRepository,
    private val strategyPaper: PaperRepository,
    private val trading: TradingPreferences,
    private val portfolio: PortfolioRepository,
    private val holdings: HoldingsRepository,
    private val charts: ChartPreferences,
    private val autoTrader: AutoTraderRepository,
    private val notes: ResearchNoteRepository,
) {
    /** Whether restoring [books] would leave this phone's auto trader as it is although they carry one. */
    fun keepsOwnTrader(books: Map<String, String>): Boolean = "autoTrader" in books && autoTrader.started

    fun export(): Map<String, String> = mapOf(
        "paper" to paper.export(),
        "scanPaper" to scanPaper.export(),
        "strategyPaper" to strategyPaper.export(),
        "journal" to trading.exportJournal(),
        "portfolio" to portfolio.export(),
        "holdings" to holdings.export(),
        "notes" to notes.export(),
        "chartLines" to charts.exportDrawings(),
    ) + listOfNotNull(autoTrader.export()?.let { "autoTrader" to it })

    /** Merges, never replaces, like the feeds; returns how many rows were new. */
    fun restore(books: Map<String, String>): Int = books.entries.sumOf { (name, raw) ->
        when (name) {
            "paper" -> paper.restore(raw)
            "scanPaper" -> scanPaper.restore(raw)
            "strategyPaper" -> strategyPaper.restore(raw)
            "journal" -> trading.restoreJournal(raw)
            "portfolio" -> portfolio.restore(raw)
            "holdings" -> holdings.restore(raw)
            "notes" -> notes.restore(raw)
            "chartLines" -> charts.restoreDrawings(raw)
            "autoTrader" -> autoTrader.restore(raw)
            else -> 0
        }
    }
}
