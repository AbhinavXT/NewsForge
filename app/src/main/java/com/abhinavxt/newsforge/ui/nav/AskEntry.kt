package com.abhinavxt.newsforge.ui.nav

/** What the Ask entry of the bar and the rail does on the page being looked at. */
sealed interface AskTarget {
    /** The Ask page is already the page. */
    data object Nothing : AskTarget

    /** The questions sheet of the article in the reader. */
    data class Article(val url: String) : AskTarget

    /** The questions sheet of the PDF in the viewer. */
    data class Document(val url: String) : AskTarget

    /** The Ask page, about [symbol] when the page is about one stock. */
    data class Page(val symbol: String?) : AskTarget
}

/** [asking], the link whose questions sheet is open, for as long as its article or PDF is the page; null once left. */
fun askingOn(current: Detail?, asking: String?): String? = asking?.takeIf {
    it == when (current) {
        is Detail.Reader -> current.url
        is Detail.Filing -> current.url
        else -> null
    }
}

/**
 * @param current the screen on top; null for a tab's root.
 * @param articleReady whether the article in the reader, or the PDF in the viewer, has loaded.
 * @param shown the stock picked on a screen that lets another be chosen than it opened on.
 */
fun askTarget(current: Detail?, articleReady: Boolean = false, shown: String? = null): AskTarget = when {
    current is Detail.Ask -> AskTarget.Nothing
    current is Detail.Reader && articleReady -> AskTarget.Article(current.url)
    current is Detail.Filing && articleReady -> AskTarget.Document(current.url)
    else -> AskTarget.Page(subjectSymbol(current, shown))
}

/** The one stock a screen is about, or null for none or several. */
fun subjectSymbol(detail: Detail?, shown: String? = null): String? = when (detail) {
    is Detail.Symbol -> detail.symbol
    is Detail.Chart -> detail.symbol
    is Detail.Accounts -> detail.symbol
    is Detail.Documents -> detail.symbol
    is Detail.Filing -> detail.symbol
    is Detail.Note -> detail.symbol
    is Detail.Peers -> detail.symbol
    is Detail.Web -> detail.symbol
    is Detail.StrategyLab -> shown ?: detail.symbol
    // The chain opens on an index, which is no company.
    is Detail.Options -> (shown ?: detail.symbol).takeUnless { it in INDEX_CHAINS }
    else -> null
}?.takeIf { it.isNotBlank() }

private val INDEX_CHAINS = setOf("NIFTY", "BANKNIFTY", "FINNIFTY", "MIDCPNIFTY", "NIFTYNXT50")
