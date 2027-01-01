package com.abhinavxt.newsforge.ui.nav

/** Top-level destinations, one per bottom-bar entry. */
enum class Tab(val label: String) {
    /** First in the bar, and where a cold start and back from another tab's root land. */
    HOME("Home"),
    NEWS("Markets"),
    CALENDAR("Calendar"),
    DESK("Desk"),
    PORTFOLIO("Portfolio"),
}

/** Something pushed on top of a tab. */
sealed interface Detail {
    /** The app's settings, reached from Home's header. */
    data object Settings : Detail

    /** [tab] is the stock page's tab to open on; null for the last one used. */
    data class Symbol(val symbol: String, val tab: Int? = null) : Detail

    /** One company's chart over the whole screen, with drawing tools. */
    data class Chart(val symbol: String) : Detail

    /** The sector rollup. Carries nothing: it summarises the whole stored window. */
    data object Sectors : Detail

    /** The F&O order-block board, scanned on this phone. Carries nothing: there is one board. */
    data object Board : Detail

    /** The on-phone screeners, market movers and index options. */
    /** [scan] is the id of a saved scan to open; null for the page as it was. */
    data class Scans(val scan: String? = null) : Detail

    /** The trading day: mood, pre-open gaps, game plan, leaders, delivery, block deals. */
    data object Today : Detail

    /** Trades logged from the planner, and how each setup has paid. */
    data object Journal : Detail

    /** A company's accounts in full. */
    data class Accounts(val symbol: String) : Detail

    /** What a company has published. */
    data class Documents(val symbol: String, val announcements: Boolean = false) : Detail

    /** Find a stock, or pick from the best scores. */
    data object Research : Detail

    /** Every note the reader wrote. */
    data object Notes : Detail

    /** One stock's note. */
    data class Note(val symbol: String) : Detail

    /** What changed at the followed and held stocks. */
    data object Changes : Detail

    /** A universe of stocks ranked on a rule-based score. */
    data object Rankings : Detail

    /** The IPO board: grey-market premiums, subscription, dates and IPO news. */
    data object Ipos : Detail

    /** One issue's full record. [name] titles the screen until the record arrives. */
    data class Ipo(val id: Int, val name: String) : Detail

    /** An article opened in the in-app reader. */
    data class Reader(val url: String) : Detail

    /** A PDF drawn in the app. [symbol] is the company it was opened from or is about. */
    data class Filing(val url: String, val title: String? = null, val symbol: String? = null) : Detail

    /** Unread stories one at a time. The queue itself is held by the shell. */
    data object CatchUp : Detail

    /** Words the reader wants to hear of in filings, and the filings that held them. */
    data object Words : Detail

    /** The reader's own named lists of stocks. [id] is the list to open on; null for all of them. */
    data class Lists(val id: String? = null) : Detail

    /** The list of market tools: options, heatmap, compare, results, insiders, funds. */
    data object Tools : Detail

    /** One underlying's option chain and payoff builder. */
    data class Options(val symbol: String = "NIFTY") : Detail

    data object Heatmap : Detail

    /** The news sources: switch, add and edit them. */
    data object Feeds : Detail

    /** Stocks on one rebased chart; [symbols] are the ones it opens with. */
    data class Compare(val symbols: List<String> = emptyList()) : Detail

    data object Earnings : Detail

    data object Insiders : Detail

    /** What well-known investors own. */
    data object Investors : Detail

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

    /** The week behind and the one ahead, for the followed and held stocks. */
    data object WeeklyReview : Detail

    /** What to focus on this morning, and why. */
    data object MorningBrief : Detail

    /** Trading rules tested on one stock, [symbol] to start with, or a whole index. */
    data class StrategyLab(val symbol: String = "") : Detail

    /** Stocks below fair value that are rising and beating the Nifty. */
    data object Value : Detail

    /** Stocks whose buyers took home far more than usual. */
    data object Delivery : Detail

    /** The reader's Zerodha account, read-only. */
    data object Kite : Detail

    /** Zerodha's login page and nothing else. */
    data object ZerodhaLogin : Detail

    /** What the reader's funds hold and how they overlap. */
    data object FundXray : Detail

    /** Ask NewsForge over the app's own data. [symbol] is the stock it was opened from. */
    data class Ask(val symbol: String? = null) : Detail

    /** The portfolio X-ray: returns against Nifty, concentration, risk and tax. */
    data object Portfolio : Detail

    /** FII/DII cash flows and sector rotation. */
    data object Flows : Detail

    /** The paper-only automatic trader. */
    data object AutoTrader : Detail

    /** Paper trades: positions opened from the planner with no money at risk. */
    data class Paper(val symbol: String? = null, val plan: com.abhinavxt.newsforge.core.plan.PaperPrefill? = null) : Detail
}

/**
 * Where the app is.
 *
 * Each tab keeps its own stack, which is the behaviour people expect: opening a company
 * from the calendar, switching to News and switching back should return you to that
 * company, not to the calendar root.
 */
data class NavState(
    val tab: Tab = Tab.HOME,
    val stacks: Map<Tab, List<Detail>> = emptyMap(),
) {
    val current: Detail? get() = stacks[tab]?.lastOrNull()
}

/**
 * Whether the feed's search outlives this move. It does on the feed, and on what its results
 * open: a story, a stock or the catch-up pile, with anything reached from those.
 */
fun keepsFeedSearch(state: NavState): Boolean {
    if (state.tab != Tab.NEWS) return false
    return when (state.stacks[Tab.NEWS]?.firstOrNull()) {
        null, is Detail.Symbol, is Detail.Reader, is Detail.Filing, is Detail.Ask, Detail.CatchUp -> true
        else -> false
    }
}

/** Names one screen's saved state. Depth keeps a destination opened twice in a stack apart. */
fun screenKey(tab: Tab, depth: Int, detail: Detail?): String = "${tab.name}/$depth/$detail"

/** Every screen that can still be gone back or switched to: each tab's root and its stack. */
fun NavState.screenKeys(): Set<String> = Tab.entries.flatMapTo(mutableSetOf()) { tab ->
    (listOf(null) + stacks[tab].orEmpty()).mapIndexed { depth, detail -> screenKey(tab, depth, detail) }
}

/**
 * Navigation as pure state transitions.
 *
 * Written out rather than delegated to navigation-compose. That library earns its keep
 * with deep links, typed arguments and complex nested graphs; this app has a few tabs and
 * detail screens taking a string or two. What it does buy here is testability — the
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

    /**
     * Opens [detail] from a list that stays visible next to it. A stock or article already
     * open over that list is replaced, so trying five rows does not take five backs to undo.
     * Anything else is pushed as usual.
     */
    fun openBeside(state: NavState, detail: Detail): NavState {
        val stack = state.stacks[state.tab].orEmpty()
        if (stack.lastOrNull() == detail) return state
        val replaces = opensBeside(detail) && detailOverList(state.tab, stack)
        return if (replaces) state.copy(stacks = state.stacks + (state.tab to stack.dropLast(1) + detail))
        else push(state, detail)
    }

    /** Pushes onto [tab], switching to it first. Used when one tab links into another. */
    fun pushOn(state: NavState, tab: Tab, detail: Detail): NavState =
        push(state.copy(tab = tab), detail)

    /** Shows [detail] on [tab]: back to it when it is already in that stack, else pushed. */
    fun returnTo(state: NavState, tab: Tab, detail: Detail): NavState {
        val stack = state.stacks[tab].orEmpty()
        val at = stack.lastIndexOf(detail)
        return if (at < 0) pushOn(state, tab, detail)
        else state.copy(tab = tab, stacks = state.stacks + (tab to stack.take(at + 1)))
    }

    /**
     * @return the state after back, or null when there is nothing left to pop — the
     *   caller should then let the system handle it and leave the app, rather than
     *   trapping the user on the Home tab forever.
     */
    fun pop(state: NavState): NavState? {
        val stack = state.stacks[state.tab].orEmpty()
        if (stack.isNotEmpty()) {
            return state.copy(stacks = state.stacks + (state.tab to stack.dropLast(1)))
        }
        if (state.tab != Tab.HOME) return state.copy(tab = Tab.HOME)
        return null
    }
}
