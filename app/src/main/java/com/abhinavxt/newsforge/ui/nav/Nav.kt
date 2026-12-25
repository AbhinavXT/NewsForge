package com.abhinavxt.newsforge.ui.nav

/** Top-level destinations, one per bottom-bar entry. */
enum class Tab(val label: String) {
    /** The market feed. Named for what it covers now that there is a second news tab. */
    NEWS("Markets"),

    /** General news — politics, science, international — kept apart from the markets. */
    WORLD("World"),
    CALENDAR("Calendar"),
    DESK("Desk"),
    FEEDS("Feeds"),
    SETTINGS("Settings"),
}

/** Something pushed on top of a tab. */
sealed interface Detail {
    data class Symbol(val symbol: String) : Detail

    /** One company's chart over the whole screen, with drawing tools. */
    data class Chart(val symbol: String) : Detail

    /** The sector rollup. Carries nothing: it summarises the whole stored window. */
    data object Sectors : Detail

    /** The desk's F&O order-block board. Carries nothing: there is one board. */
    data object Board : Detail

    /** The on-phone screeners, market movers and index options. */
    data object Scans : Detail

    /** The trading day: mood, pre-open gaps, game plan, leaders, delivery, block deals. */
    data object Today : Detail

    /** Trades logged from the planner, and how each setup has paid. */
    data object Journal : Detail

    /** One company's public-data report; an empty symbol opens on the search box. */
    data class Research(val symbol: String = "") : Detail

    /** A universe of stocks ranked on a rule-based score. */
    data object Rankings : Detail

    /** The IPO board: grey-market premiums, subscription, dates and IPO news. */
    data object Ipos : Detail

    /** One issue's full record. [name] titles the screen until the record arrives. */
    data class Ipo(val id: Int, val name: String) : Detail

    /** An article opened in the in-app reader. */
    data class Reader(val url: String) : Detail

    /** Unread stories one at a time. The queue itself is held by the shell. */
    data object CatchUp : Detail

    /** The list of market tools: options, heatmap, compare, results, insiders, funds. */
    data object Tools : Detail

    /** One underlying's option chain and payoff builder. */
    data class Options(val symbol: String = "NIFTY") : Detail

    data object Heatmap : Detail

    /** Stocks on one rebased chart; [symbols] are the ones it opens with. */
    data class Compare(val symbols: List<String> = emptyList()) : Detail

    data object Earnings : Detail

    data object Insiders : Detail

    data object Funds : Detail
    data object Learn : Detail
    data object ScoreCheck : Detail

    /** The buy-strength score replayed on two years of prices. */
    data object Backtest : Detail

    /** Typed-in and desk-held positions, each with its buy strength. */
    data object Holdings : Detail

    /** A company's materials, deals and partners as a graph; an empty symbol opens on the search box. */
    data class Web(val symbol: String = "") : Detail

    /** Everyone who uses one material; [material] is its enum name. */
    data class MaterialUsers(val material: String) : Detail

    /** A company beside others in its industry. */
    data class Peers(val symbol: String) : Detail

    /** Trading a stock's past one day at a time. */
    data object Replay : Detail

    /** What fell hard today and why, and which stocks swing enough in a day to matter. */
    data object Swings : Detail

    /** What to focus on this morning, and why. */
    data object MorningBrief : Detail

    /** Trading rules tested on one stock or a whole index. */
    data object StrategyLab : Detail

    /** Stocks below fair value that are rising and beating the Nifty. */
    data object Value : Detail

    /** Stocks whose buyers took home far more than usual. */
    data object Delivery : Detail

    /** The reader's Zerodha account, read-only. */
    data object Kite : Detail

    /** What the reader's funds hold and how they overlap. */
    data object FundXray : Detail

    /** Ask NewsForge: Claude over the app's own data. */
    data object Ask : Detail

    /** The portfolio X-ray: returns against Nifty, concentration, risk and tax. */
    data object Portfolio : Detail

    /** FII/DII cash flows and sector rotation. */
    data object Flows : Detail

    /** Paper trades: positions opened from the planner with no money at risk. */
    data class Paper(val symbol: String? = null) : Detail
}

/**
 * Where the app is.
 *
 * Each tab keeps its own stack, which is the behaviour people expect: opening a company
 * from the calendar, switching to News and switching back should return you to that
 * company, not to the calendar root.
 */
data class NavState(
    val tab: Tab = Tab.NEWS,
    val stacks: Map<Tab, List<Detail>> = emptyMap(),
) {
    val current: Detail? get() = stacks[tab]?.lastOrNull()
}

/**
 * Navigation as pure state transitions.
 *
 * Written out rather than delegated to navigation-compose. That library earns its keep
 * with deep links, typed arguments and complex nested graphs; this app has three tabs and
 * one detail screen taking a single string. What it does buy here is testability — the
 * awkward cases below (re-selecting a tab, back at a root) are exactly the ones that get
 * silently wrong, and they are covered.
 */
object Nav {

    fun selectTab(state: NavState, tab: Tab): NavState =
        if (state.tab == tab) {
            // Re-selecting the current tab pops it to its root — the standard gesture for
            // "get me back to the top of this section".
            state.copy(stacks = state.stacks + (tab to emptyList()))
        } else {
            state.copy(tab = tab)
        }

    fun push(state: NavState, detail: Detail): NavState {
        val stack = state.stacks[state.tab].orEmpty()
        // Pushing the destination already on top is a no-op rather than a duplicate, so a
        // double tap does not need two presses of back to undo.
        if (stack.lastOrNull() == detail) return state
        return state.copy(stacks = state.stacks + (state.tab to stack + detail))
    }

    /** Pushes onto [tab], switching to it first. Used when one tab links into another. */
    fun pushOn(state: NavState, tab: Tab, detail: Detail): NavState =
        push(state.copy(tab = tab), detail)

    /**
     * @return the state after back, or null when there is nothing left to pop — the
     *   caller should then let the system handle it and leave the app, rather than
     *   trapping the user on the News tab forever.
     */
    fun pop(state: NavState): NavState? {
        val stack = state.stacks[state.tab].orEmpty()
        if (stack.isNotEmpty()) {
            return state.copy(stacks = state.stacks + (state.tab to stack.dropLast(1)))
        }
        if (state.tab != Tab.NEWS) return state.copy(tab = Tab.NEWS)
        return null
    }
}
