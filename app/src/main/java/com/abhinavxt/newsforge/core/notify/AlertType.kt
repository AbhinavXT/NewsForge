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
    /** Off with the main Alerts switch. */
    val mainSwitch: Boolean,
    /** Held back in quiet hours. */
    val quiet: Boolean,
    val note: String,
) {
    STORY("News on followed and held stocks, and the market-wide big ones", "post", true, true, true, ""),
    QUIET_DIGEST("What quiet hours held back", "postDigest", true, true, true, "Once, after they end."),
    PRICE("Price alerts", "postPriceAlerts", true, false, false, "When the price crosses your level."),
    INDICATOR("Indicator alerts", "postIndicatorAlerts", true, false, false, "When your formula turns true."),
    PAPER("Paper trade fills and exits", "postSetup", true, false, false, "Against the latest price seen."),
    SETUP("Opening-range breakouts and live scans", "postSetup", true, true, true, "While the market is open: breakouts every 5 minutes, scans every 10, or about every 15 without the live watch."),
    PREOPEN("Pre-open gaps", "postScanDigest", true, true, true, "09:08 to 09:30 only, so a late check can miss it."),
    BOARD("Board traps and reversals", "postBoard", true, true, true, "While the market is open, with a Zerodha login: every 5 minutes, or about every 15 without the live watch."),
    LOGIN("Zerodha login reminder", "postLoginReminder", true, true, true, "Trading mornings, when not logged in."),
    EVENT("Results and other dates", "postEvents", false, true, true, "Ahead of the date."),
    LINK("Materials and partners of followed stocks", "postSetup", false, true, true, "On an unusual move or news."),
    MORNING_BRIEF("Morning brief", "postMorningBrief", false, false, false, "Before the open, if turned on."),
    EVENING_WRAP("Evening wrap", "postEveningWrap", false, false, false, "After the close, if turned on."),
    SCAN_DIGEST("Scan digests", "postScanDigest", false, false, false, "Before the open and after the close."),
    FLIPS("Strategy flips", "postScanDigest", false, true, false, "After the close."),
    THESIS("News against your reason for holding", "postThesis", false, true, true, "When such a story arrives."),
    STRENGTH("Buy-strength band changes", "postStrengthChanges", false, true, false, "After the close."),
    NOTABLES("Insider trades and delivery spikes", "postScanDigest", false, true, true, "After the close.");

    val line: String
        get() {
            val by = if (live) "live watch and background sync" else "background sync"
            val obeys = when {
                mainSwitch && quiet -> "Off with Alerts, silent in quiet hours."
                mainSwitch -> "Off with Alerts; ignores quiet hours."
                else -> "Ignores the Alerts switch and quiet hours."
            }
            return "$title: $by. $note".trimEnd() + " " + obeys
        }
}
