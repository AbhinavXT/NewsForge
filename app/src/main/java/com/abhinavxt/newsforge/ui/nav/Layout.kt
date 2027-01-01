package com.abhinavxt.newsforge.ui.nav

/** How wide the window is: under 600dp, 600 to 839dp, or 840dp and more. */
enum class WidthClass { COMPACT, MEDIUM, EXPANDED }

private const val MEDIUM_WIDTH_DP = 600
private const val EXPANDED_WIDTH_DP = 840

/** Below this a window is a phone on its side: it keeps one pane, however wide. */
private const val TWO_PANE_HEIGHT_DP = 480

fun widthClass(widthDp: Int): WidthClass = when {
    widthDp < MEDIUM_WIDTH_DP -> WidthClass.COMPACT
    widthDp < EXPANDED_WIDTH_DP -> WidthClass.MEDIUM
    else -> WidthClass.EXPANDED
}

/** An entry of the dock this wide holds its longest label at the dock's largest text. */
private const val DOCK_ENTRY_DP = 48f

/**
 * The font scale the dock's labels stop growing at, [widthDp] being the window's width:
 * [largest], or less where that many entries would not hold "Portfolio".
 */
fun dockFontCap(widthDp: Float, entries: Int, largest: Float): Float = minOf(largest, widthDp / entries / DOCK_ENTRY_DP)

/** A side rail takes the place of the bottom dock on anything wider than a phone held upright. */
fun usesRail(width: WidthClass): Boolean = width != WidthClass.COMPACT

/**
 * The list and the detail to show side by side, as indices into the tab's [stack], or null
 * for one pane. A list index of -1 is the tab's own root.
 */
fun panes(tab: Tab, stack: List<Detail>, widthDp: Int, heightDp: Int): Pair<Int, Int>? {
    if (widthClass(widthDp) != WidthClass.EXPANDED || heightDp < TWO_PANE_HEIGHT_DP) return null
    if (!detailOverList(tab, stack)) return null
    return stack.lastIndex - 1 to stack.lastIndex
}

/**
 * Whether a single pane showing this screen is held to a readable width. Charts, grids and
 * wide tables use the whole window. A null [detail] is the root of [tab].
 */
fun capsWidth(tab: Tab, detail: Detail?): Boolean = when (detail) {
    null -> tab != Tab.DESK
    is Detail.Chart, is Detail.Heatmap, is Detail.Options, is Detail.Board,
    is Detail.Compare, is Detail.Scans,
    -> false
    else -> true
}

/** A stock, an article or a PDF: what can sit next to the list it was opened from. */
internal fun opensBeside(detail: Detail): Boolean = detail is Detail.Symbol || detail is Detail.Reader || detail is Detail.Filing

/** Whether the top of [stack] is a stock, article or PDF with a list directly beneath it. */
internal fun detailOverList(tab: Tab, stack: List<Detail>): Boolean {
    val top = stack.lastOrNull() ?: return false
    if (!opensBeside(top)) return false
    return when (stack.getOrNull(stack.lastIndex - 1)) {
        null -> tab == Tab.HOME || tab == Tab.NEWS
        is Detail.Scans, is Detail.Lists, is Detail.Research, is Detail.Rankings, is Detail.WeeklyReview -> true
        else -> false
    }
}
