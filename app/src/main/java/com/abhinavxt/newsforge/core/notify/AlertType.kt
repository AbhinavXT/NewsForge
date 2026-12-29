package com.abhinavxt.newsforge.core.notify

/**
 * Every kind of alert the app sends, and what checks it. The help page is drawn from this list,
 * and a test fails when the notifier gains a way to post that no entry names.
 *
 * @param poster the Notifier function that posts it.
 * @param live checked by the live watch's tick as well as the background sync.
 */
enum class AlertType(
    val title: String,
    val poster: String,
    val live: Boolean,
    /** Held back in quiet hours. */
    val quiet: Boolean,
    val note: String,
    /** What checks it, when that is neither the live watch nor the background sync. */
    private val checkedBy: String? = null,
) {
    STORY("News on followed and held stocks, and the market-wide big ones", "post", true, true, ""),
    WORDS("Words you chose, found in a company's filing", "postWords", true, true, "One notice for all a check found; what quiet hours held rings after them."),
    QUIET_DIGEST("What quiet hours held back", "postDigest", true, true, "Once, after they end."),
    PRICE("Price alerts", "postPriceAlerts", true, false, "When the price crosses your level."),
    INDICATOR("Indicator alerts", "postIndicatorAlerts", true, false, "When your formula turns true."),
    PAPER("Paper trade fills and exits", "postSetup", true, false, "Against the latest price seen."),
    SETUP("Opening-range breakouts and live scans", "postSetup", true, true, "While the market is open: breakouts every 5 minutes, scans every 10, or about every 15 without the live watch."),
    PREOPEN("Pre-open gaps", "postScanDigest", true, true, "09:08 to 09:30 only, so a late check can miss it."),
    BOARD("Board traps and reversals", "postBoard", true, true, "While the market is open, with a Zerodha login: every 5 minutes, or about every 15 without the live watch."),
    LOGIN("Zerodha login reminder", "postLoginReminder", true, true, "Trading mornings, when not logged in."),
    EVENT("Results and other dates", "postEvents", false, true, "Ahead of the date."),
    LINK("Materials and partners of followed stocks", "postSetup", false, true, "On an unusual move or news."),
    MORNING_BRIEF("Morning brief", "postMorningBrief", false, false, "Before the open, if turned on."),
    EVENING_WRAP("Evening wrap", "postEveningWrap", false, false, "After the close, if turned on."),
    SCAN_DIGEST("Scan digests", "postScanDigest", false, false, "Before the open and after the close."),
    SCAN_ALERT("Stocks newly entering a scan you chose", "postScanAlert", true, true, "After the close; some scans also every 10 minutes while the market is open."),
    NOTE("The condition in your note on a stock", "postNoteCondition", false, true, "After the close, once, until you watch it again."),
    FLIPS("Strategy flips", "postScanDigest", false, false, "After the close."),
    THESIS("News against your reason for holding", "postThesis", false, true, "When such a story arrives."),
    STRENGTH("Buy-strength band changes", "postStrengthChanges", false, false, "After the close."),
    NOTABLES("Insider trades and delivery spikes", "postScanDigest", false, true, "After the close."),
    RESULTS("Results of followed and held stocks", "postResults", false, true, "After the filing, once a quarter."),
    WEEKLY("Weekly review", "postWeekly", false, true, "Sunday evening."),
    SCHEDULED("Commands you scheduled on the Desk tab", "postScheduled", false, true, "On trading days.", "about the time you set");

    val line: String
        get() {
            val by = checkedBy ?: if (live) "live watch and background sync" else "background sync"
            val obeys = if (quiet) "Off with Alerts, silent in quiet hours." else "Off with Alerts; ignores quiet hours."
            return "$title: $by. $note".trimEnd() + " " + obeys
        }
}
