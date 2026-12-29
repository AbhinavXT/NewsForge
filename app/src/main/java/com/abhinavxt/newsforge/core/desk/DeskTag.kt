package com.abhinavxt.newsforge.core.desk

/** The chips above the log. [empty] is said when nothing is under one. */
enum class DeskFilter(val label: String, val empty: String) {
    ALL("All", ""),
    ALERTS("Alerts", "No alerts yet. Price and indicator alerts, pre-open gaps, insider trades and delivery spikes land here."),
    SCANS("Scans", "No scans yet. Scan summaries and alerts, live set-ups and Board flags land here."),
    STRATEGIES("Strategies", "No strategy flips or auto trader notes yet."),
    MINE("My commands", "Nothing typed yet. Type help to see what you can ask."),
    ;

    /** The stored labels it shows; none for [ALL], which shows every row. */
    val tags: List<String> get() = DeskTag.entries.filter { it.filter == this }.map { it.label }
}

/** What kind of row it is. [label] is shown and stored, so one in use is never renamed. */
enum class DeskTag(val label: String, val filter: DeskFilter) {
    PRICE("Price", DeskFilter.ALERTS),
    INDICATOR("Indicator", DeskFilter.ALERTS),
    PRE_OPEN("Pre-open", DeskFilter.ALERTS),
    INSIDER("Insider", DeskFilter.ALERTS),
    DELIVERY("Delivery", DeskFilter.ALERTS),
    SCAN("Scan", DeskFilter.SCANS),
    SCAN_ALERT("Scan alert", DeskFilter.SCANS),
    SET_UP("Set-up", DeskFilter.SCANS),
    BOARD("Board", DeskFilter.SCANS),
    STRATEGY("Strategy", DeskFilter.STRATEGIES),
    AUTO_TRADER("Auto trader", DeskFilter.STRATEGIES),
    YOU("You", DeskFilter.MINE),
    ANSWER("Answer", DeskFilter.MINE),
    /** A line that ran by itself, or the note that it did not. */
    SCHEDULED("Scheduled", DeskFilter.MINE),
}
