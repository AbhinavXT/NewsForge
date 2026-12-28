package com.abhinavxt.newsforge.core.home

/** One entry on a long press of the launcher icon. */
sealed interface LauncherShortcut {
    val id: String

    data class Screen(val screen: PinScreen) : LauncherShortcut {
        override val id get() = "screen:${screen.id}"
    }

    data class Stock(val symbol: String) : LauncherShortcut {
        override val id get() = "stock:$symbol"
    }
}

/** What the app offers on a long press of its launcher icon, and what it accepts back from there. */
object LauncherShortcuts {
    /** The screens offered, in order, where stocks leave room. */
    val SCREENS = listOf(PinScreen.SCANS, PinScreen.IPOS, PinScreen.ASK, PinScreen.PAPER)

    /** Launchers draw about this many. */
    const val MAX_SHOWN = 4
    const val MAX_STOCKS = 2

    /** The screen called [id]; null for anything else, as another app can send any text. */
    fun screen(id: String?): PinScreen? = PinScreen.entries.firstOrNull { it.id == id }

    /** Whether [id] is a stock's shortcut for one that [pins] no longer holds. */
    fun unpinned(id: String, pins: List<HomePin>): Boolean = id.startsWith("stock:") && pins.none { it.key == id }

    /**
     * The first pinned stocks in Home's order, then screens. [launcherMax] is what the launcher
     * takes for one activity.
     */
    fun select(pins: List<HomePin>, launcherMax: Int): List<LauncherShortcut> {
        val stocks = pins.filterIsInstance<HomePin.Stock>().take(MAX_STOCKS).map { LauncherShortcut.Stock(it.symbol) }
        return (stocks + SCREENS.map { LauncherShortcut.Screen(it) }).take(launcherMax.coerceIn(0, MAX_SHOWN))
    }
}
