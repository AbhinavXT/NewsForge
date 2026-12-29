package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.backup.FollowedBackup
import com.abhinavxt.newsforge.core.backup.MuteBackup
/** Everything the reader has recorded about their own trades and stocks, and their chart lines and columns, for the backup file. */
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
    private val columns: ColumnChoices,
    private val forecasts: ForecastRepository,
    private val words: WordAlertRepository,
    private val investors: FollowedInvestors,
    private val lists: NamedLists,
    shortcutStore: () -> DeskShortcuts,
) {
    /** Read only on an export or a restore: this is built at launch, on the main thread. */
    private val shortcuts by lazy(shortcutStore)

    /** Whether restoring [books] would leave this phone's auto trader as it is although they carry one. */
    fun keepsOwnTrader(books: Map<String, String>): Boolean = "autoTrader" in books && autoTrader.started

    /** Stocks whose words in [books] restoring them would leave out; to be asked before [restore]. */
    fun wordsNotTaken(books: Map<String, String>): List<String> =
        (holdings.wordsNotTaken(books["holdings"].orEmpty()) + notes.wordsNotTaken(books["notes"].orEmpty())).distinct().sorted()

    /** Stocks with note text typed and not saved, which no backup holds. */
    fun unsavedNotes(): List<String> = notes.drafts().sorted()

    fun export(): Map<String, String> = mapOf(
        "paper" to paper.export(),
        "scanPaper" to scanPaper.export(),
        "strategyPaper" to strategyPaper.export(),
        "journal" to trading.exportJournal(),
        "portfolio" to portfolio.export(),
        "holdings" to holdings.export(),
        "notes" to notes.export(),
        "columns" to columns.export(),
        "forecasts" to forecasts.export(),
        "chartLines" to charts.exportDrawings(),
        "wordAlerts" to words.export(),
        "investors" to investors.export(),
        "lists" to lists.export(),
        "deskShortcuts" to shortcuts.export(),
    ) + listOfNotNull(autoTrader.export()?.let { "autoTrader" to it })

    /** How many words for filings are saved; [restore] adds to them, and they are not in its count. */
    val wordCount: Int get() = words.alerts.value.size

    /** How many holders are followed; like the words, not in [restore]'s count. */
    val followedCount: Int get() = investors.names.value.size

    /** How many named lists there are; like the words, not in [restore]'s count. */
    val listCount: Int get() = lists.lists.value.size

    /** How many commands are pinned; like the words, not in [restore]'s count. */
    val pinCount: Int get() = shortcuts.state.value.pins.size

    /** How many commands are scheduled; like the words, not in [restore]'s count. */
    val scheduleCount: Int get() = shortcuts.state.value.schedules.size

    /** How many of the reader's table and figure choices were taken; they are not rows, so [restore] leaves them. */
    fun restoreChoices(books: Map<String, String>): Int = books["columns"]?.let(columns::restore) ?: 0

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
            "forecasts" -> forecasts.restore(raw)
            "chartLines" -> charts.restoreDrawings(raw)
            "autoTrader" -> autoTrader.restore(raw)
            // Words are not rows, so they are not in the count.
            "wordAlerts" -> 0.also { words.restore(raw) }
            "investors" -> 0.also { investors.restore(raw) }
            "lists" -> 0.also { lists.restore(raw) }
            "deskShortcuts" -> 0.also { shortcuts.restore(raw) }
            else -> 0
        }
    }

    companion object {
        /** What a restore says of what it added. */
        fun restoredNote(rows: Int, choices: Int, words: Int = 0, names: Int = 0, followed: FollowedRestore = FollowedRestore(), lists: Int = 0, mutes: MuteRestore = MuteRestore(), pins: Int = 0, schedules: Int = 0): String =
            (if (rows > 0) ". $rows trades, holdings, notes, forecasts and chart lines added" else "") +
                (if (choices > 0) ". Table columns and figures restored" else "") +
                (if (words > 0) ". Words for filings restored: $words" else "") +
                (if (names > 0) ". Followed investors restored: $names" else "") +
                (if (lists > 0) ". Lists restored: $lists" else "") +
                (if (pins > 0) ". Pinned commands restored: $pins" else "") +
                (if (schedules > 0) ". Scheduled commands restored, and set to run: $schedules" else "") +
                listOfNotNull(
                    "followed stocks added: ${followed.stocks}".takeIf { followed.stocks > 0 },
                    "alert levels added: ${followed.alerts}".takeIf { followed.alerts > 0 },
                ).joinToString().let { if (it.isEmpty()) "" else ". " + it.replaceFirstChar(Char::uppercaseChar) } +
                (if (followed.leftOut > 0) {
                    ". Followed stocks left out: ${followed.leftOut} (a file brings at most ${FollowedBackup.MAX_FOLLOWS})"
                } else {
                    ""
                }) +
                (if (mutes.added > 0) ". Mutes added: ${mutes.added}" else "") +
                (if (mutes.leftOut > 0) ". Mutes left out: ${mutes.leftOut} (a file brings at most ${MuteBackup.MAX_MUTES})" else "") +
                (if (mutes.unknownKinds.isNotEmpty()) {
                    ". Mutes skipped, of kinds this version does not know: ${mutes.unknownKinds.take(3).joinToString()}" +
                        (if (mutes.unknownKinds.size > 3) " and ${mutes.unknownKinds.size - 3} more" else "")
                } else {
                    ""
                })
    }
}
