package com.abhinavxt.newsforge.core.notify

/**
 * Every kind of alert the app sends, and what checks it. The help page is drawn from this list,
 * and a test fails when the notifier gains a way to post that no entry names.
 *
 * @param poster the Notifier function that posts it.
 * @param live checked by the live watch's tick as well as the background sync.
 */
enum class AlertType(val title: String, val poster: String, val live: Boolean, val note: String) {
    STORY("News on followed and held stocks, and the market-wide big ones", "post", true, "Held back in quiet hours."),
    QUIET_DIGEST("What quiet hours held back", "postDigest", true, "Once, after they end."),
    PRICE("Price alerts", "postPriceAlerts", true, "When the price crosses your level."),
    INDICATOR("Indicator alerts", "postIndicatorAlerts", true, "When your formula turns true."),
    PAPER("Paper trade fills and exits", "postSetup", true, "Against the latest price seen."),
    SETUP("Opening-range breakouts and live scans", "postSetup", true, "While the market is open."),
    PREOPEN("Pre-open gaps", "postScanDigest", true, "09:08 to 09:30 only, so a late check can miss it."),
    BOARD("Board traps and reversals", "postBoard", true, "While the market is open, with a Zerodha login."),
    LOGIN("Zerodha login reminder", "postLoginReminder", true, "Trading mornings, when not logged in."),
    EVENT("Results and other dates", "postEvents", false, "Ahead of the date."),
    LINK("Materials and partners of followed stocks", "postSetup", false, "On an unusual move or news."),
    MORNING_BRIEF("Morning brief", "postMorningBrief", false, "Before the open, if turned on."),
    EVENING_WRAP("Evening wrap", "postEveningWrap", false, "After the close, if turned on."),
    SCAN_DIGEST("Scan digests", "postScanDigest", false, "Before the open and after the close."),
    FLIPS("Strategy flips", "postScanDigest", false, "After the close."),
    THESIS("News against your reason for holding", "postThesis", false, "When such a story arrives."),
    STRENGTH("Buy-strength band changes", "postStrengthChanges", false, "After the close."),
    NOTABLES("Insider trades and delivery spikes", "postScanDigest", false, "After the close.");

    val line: String get() = "$title: ${if (live) "live watch and background sync" else "background sync"}. $note"
}
