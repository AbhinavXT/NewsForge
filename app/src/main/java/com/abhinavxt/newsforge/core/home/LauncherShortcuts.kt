package com.abhinavxt.newsforge.core.home

/** What the app offers on a long press of its launcher icon, and what it accepts back from there. */
object LauncherShortcuts {
    /** The screens declared in res/xml/shortcuts.xml. */
    val SCREENS = listOf(PinScreen.SCANS, PinScreen.IPOS, PinScreen.ASK, PinScreen.PAPER)

    const val MAX_STOCKS = 4

    /** The screen called [id]; null for anything else, as another app can send any text. */
    fun screen(id: String?): PinScreen? = PinScreen.entries.firstOrNull { it.id == id }

    /**
     * The pinned stocks to publish, in Home's order. [launcherMax] is what the launcher takes for
     * one activity, which counts the declared screens too.
     */
    fun stocks(pins: List<HomePin>, launcherMax: Int): List<String> =
        pins.filterIsInstance<HomePin.Stock>()
            .map { it.symbol }
            .take((launcherMax - SCREENS.size).coerceIn(0, MAX_STOCKS))
}
