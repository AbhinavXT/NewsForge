package com.abhinavxt.newsforge.ui.ipo

import com.abhinavxt.newsforge.ui.components.UpdatedAgo
import com.abhinavxt.newsforge.ui.components.PullFill
import com.abhinavxt.newsforge.ui.components.NfPullToRefresh
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.ipo.IpoBoard
import com.abhinavxt.newsforge.core.ipo.IpoListing
import com.abhinavxt.newsforge.core.ipo.IpoParser
import com.abhinavxt.newsforge.core.ipo.IpoStatus
import com.abhinavxt.newsforge.data.WebStory
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.SegmentedControl
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.CatPolicy
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.text.DateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

@Composable
fun IpoBoardScreen(
    state: IpoBoardUiState,
    onRefresh: () -> Unit,
    onSetFilter: (IpoFilter) -> Unit,
    onSetTab: (IpoBoardTab) -> Unit,
    onOpenIpo: (IpoListing) -> Unit,
    onOpenLink: (String) -> Unit,
    onBack: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            title = "IPOs",
            subtitle = "Grey market, subscription and dates",
            onBack = onBack,
            actions = { IconCircleButton(R.drawable.ic_refresh, "Refresh", onRefresh) },
        )
        SegmentedControl(
            options = IpoBoardTab.entries.map { it.label },
            selectedIndex = state.tab.ordinal,
            onSelect = { onSetTab(IpoBoardTab.entries[it]) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp),
        )
        val busy = if (state.tab == IpoBoardTab.ISSUES) state.loading else state.newsLoading
        NfPullToRefresh(busy, onRefresh, Modifier.weight(1f)) {
            when (state.tab) {
                IpoBoardTab.ISSUES -> Issues(state, onSetFilter, onOpenIpo, onRefresh)
                IpoBoardTab.NEWS -> News(state, onOpenLink)
            }
        }
    }
}

@Composable
private fun Issues(
    state: IpoBoardUiState,
    onSetFilter: (IpoFilter) -> Unit,
    onOpenIpo: (IpoListing) -> Unit,
    onRefresh: () -> Unit,
) {
    val board = state.board
    if (board == null) {
        PullFill {
            if (!state.loading) {
                EmptyState(
                    icon = R.drawable.ic_ipo,
                    title = "No IPO data",
                    body = "Neither investorgain nor NSE answered. Check the connection and try again.",
                    actionLabel = "Try again",
                    onAction = onRefresh,
                )
            }
        }
        return
    }
    val sections = state.sections
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item("updated") { UpdatedAgo(board.fetchedAtMillis) }
        item("filters") {
            ChipStrip(Modifier.padding(vertical = 4.dp)) {
                IpoFilter.entries.forEach { f ->
                    val count = board.listings.count {
                        when (f) {
                            IpoFilter.ALL -> true
                            IpoFilter.MAINBOARD -> it.board == IpoBoard.MAINBOARD
                            IpoFilter.SME -> it.board == IpoBoard.SME
                        }
                    }
                    NfChip(f.label, selected = state.filter == f, onClick = { onSetFilter(f) }, count = count)
                }
            }
        }
        if (board.source == IpoParser.SOURCE_NSE) {
            item("nse-note") {
                Note("investorgain could not be reached, so this is NSE's list: no grey-market premiums, and issue pages are not available.")
            }
        }
        sections.forEach { (title, rows) ->
            item("t:$title") { SectionTitle(title, count = rows.size) }
            items(rows, key = { "r:${it.id}" }) { row -> IpoRow(row, onClick = { onOpenIpo(row) }) }
        }
        if (sections.isEmpty()) {
            item("none") { Note("No issues in this view.") }
        }
        item("footer") {
            Note(
                "GMP is the grey-market premium: an unofficial price dealers quote before listing. It moves fast, " +
                    "is often wrong and is not advice. Source: ${board.source}, " +
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(board.fetchedAtMillis)) + ".",
            )
        }
    }
}

@Composable
internal fun IpoRow(row: IpoListing, onClick: () -> Unit) {
    val gmpColor = gmpColor(row.gmp)
    NfCard(
        Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
        onClick = onClick.takeIf { row.id > 0 },
        rail = if (row.gmp != null) gmpColor else null,
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(
                    row.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Pill(if (row.board == IpoBoard.SME) "SME" else "Mainboard", if (row.board == IpoBoard.SME) CatPolicy else Accent)
                    Pill(statusText(row), statusColor(row.status), dot = row.status == IpoStatus.OPEN || row.status == IpoStatus.CLOSING_TODAY)
                    row.rating?.takeIf { it > 0 }?.let { Heat(it) }
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    row.gmp?.let { "GMP " + rupees(it, signed = true) } ?: "GMP —",
                    style = NumStyle,
                    fontWeight = FontWeight.Bold,
                    color = gmpColor,
                )
                row.gmpPercent?.let {
                    Text("%+.1f%%".format(Locale.US, it), style = NumStyle, color = gmpColor)
                }
                row.peakGmp?.takeIf { peak -> row.gmp != null && peak > row.gmp }?.let {
                    Text("peak " + rupees(it), style = MaterialTheme.typography.labelSmall, color = Chalk500)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Fact("Price", row.price?.let { rupees(it) })
            Fact("Est. listing", row.estimatedListing?.let { rupees(it) })
            Fact("Lot", row.lot?.let { "$it" })
            Fact("Subscribed", row.subscribed?.let { "%.2f×".format(Locale.US, it) })
        }
        val dates = listOfNotNull(
            if (row.open != null && row.close != null) "${day(row.open)} – ${day(row.close)}" else null,
            row.allotment?.let { "allot ${day(it)}" },
            row.listing?.let { "lists ${day(it)}" },
        ).joinToString(" · ")
        val money = listOfNotNull(
            row.sizeCrore?.let { "₹%,.0f Cr".format(Locale.US, it) },
            row.minInvestment?.let { "min ${compactRupees(it)}" },
            row.gainPerLot?.let { "${rupees(it, signed = true)}/lot" },
        ).joinToString(" · ")
        if (dates.isNotEmpty()) Text(dates, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 8.dp))
        if (money.isNotEmpty()) Text(money, style = MaterialTheme.typography.bodySmall, color = Chalk500)
    }
}

@Composable
private fun Fact(label: String, value: String?) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Chalk500)
        Text(value ?: "—", style = NumStyle)
    }
}

/** The site's 0–5 demand rating, as filled and empty pips. */
@Composable
private fun Heat(rating: Int) {
    Text(
        "●".repeat(rating.coerceIn(0, 5)) + "○".repeat(5 - rating.coerceIn(0, 5)),
        style = MaterialTheme.typography.labelSmall,
        color = CatPolicy,
    )
}

@Composable
private fun News(state: IpoBoardUiState, onOpenLink: (String) -> Unit) {
    if (state.news.isEmpty()) {
        PullFill {
            if (!state.newsLoading) {
                EmptyState(icon = R.drawable.ic_news, title = "No IPO news", body = "Google News had nothing from the last few days.")
            }
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        items(state.news, key = { it.link }) { StoryRow(it, onOpenLink) }
        item("src") { Note("Headlines from Google News, last four days.") }
    }
}

@Composable
internal fun StoryRow(story: WebStory, onOpenLink: (String) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable { onOpenLink(story.link) }
            .padding(horizontal = ScreenGutter + 2.dp, vertical = 10.dp),
    ) {
        Text(story.title, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        val meta = listOfNotNull(
            story.source,
            story.publishedAtMillis?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) },
        )
        if (meta.isNotEmpty()) {
            Text(meta.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
internal fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = Chalk500,
        modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 10.dp),
    )
}

// ---- formatting shared with the detail screen ---------------------------------------------

private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
private val FULL_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Locale.ENGLISH)

internal fun day(date: LocalDate): String = DAY.format(date)
internal fun fullDay(date: LocalDate): String = FULL_DAY.format(date)

internal fun rupees(v: Double, signed: Boolean = false): String {
    val sign = if (signed && v > 0) "+" else if (v < 0) "−" else ""
    val abs = kotlin.math.abs(v)
    val body = if (abs == Math.floor(abs)) "%,.0f".format(Locale.US, abs) else "%,.2f".format(Locale.US, abs)
    return "$sign₹$body"
}

/** ₹14,910 · ₹2.09 L · ₹1.4 Cr: how Indian investors read amounts. */
internal fun compactRupees(v: Double): String = when {
    v >= 1e7 -> "₹%.2f Cr".format(Locale.US, v / 1e7)
    v >= 1e5 -> "₹%.2f L".format(Locale.US, v / 1e5)
    else -> "₹%,.0f".format(Locale.US, v)
}

/** Share counts in lakh or crore. */
internal fun shares(n: Long): String = when {
    n >= 10_000_000 -> "%.2f Cr".format(Locale.US, n / 1e7)
    n >= 100_000 -> "%.2f L".format(Locale.US, n / 1e5)
    else -> "%,d".format(Locale.US, n)
}

internal fun statusText(row: IpoListing): String = when (row.status) {
    IpoStatus.LISTED -> when (row.listedAbove) {
        true -> "Listed above"
        false -> "Listed below"
        null -> "Listed"
    }
    else -> row.status.label
}

@Composable
internal fun statusColor(status: IpoStatus): Color = when (status) {
    IpoStatus.OPEN -> QuoteUp
    IpoStatus.CLOSING_TODAY -> QuoteDown
    IpoStatus.UPCOMING -> Accent
    IpoStatus.CLOSED, IpoStatus.LISTED -> Chalk500
}

@Composable
internal fun gmpColor(gmp: Double?): Color = when {
    gmp == null -> Chalk500
    gmp > 0 -> QuoteUp
    gmp < 0 -> QuoteDown
    else -> Chalk500
}
