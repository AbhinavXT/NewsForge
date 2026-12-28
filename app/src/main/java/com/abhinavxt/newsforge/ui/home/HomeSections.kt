@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.abhinavxt.newsforge.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.home.AccountSource
import com.abhinavxt.newsforge.core.home.HeldTotals
import com.abhinavxt.newsforge.core.home.HomeDividend
import com.abhinavxt.newsforge.core.home.HomeDividends
import com.abhinavxt.newsforge.core.home.HomeEvent
import com.abhinavxt.newsforge.core.home.HomeLayout
import com.abhinavxt.newsforge.core.home.HomePins
import com.abhinavxt.newsforge.core.home.HomeUniverse
import com.abhinavxt.newsforge.core.home.OpenPositions
import com.abhinavxt.newsforge.core.ipo.IpoListing
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.data.HomeListState
import com.abhinavxt.newsforge.data.HomeRow
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.formatMove
import com.abhinavxt.newsforge.ui.components.moveColor
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** At this font scale and above, what stood side by side is stacked. */
@Composable
internal fun largeText(): Boolean = LocalDensity.current.fontScale >= 1.5f

@Composable
internal fun HomeHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = modifier
            .padding(start = ScreenGutter + 2.dp, end = ScreenGutter, top = 16.dp, bottom = 8.dp)
            .semantics { heading() },
    )
}

@Composable
private fun Quiet(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = Chalk500, modifier = modifier)
}

/** Shown where a part's last read failed; what it showed before stays. */
@Composable
private fun CouldNotUpdate(modifier: Modifier = Modifier, text: String = "Could not update") {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** A short text in place of content, with something to do about it. */
@Composable
private fun Notice(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Chalk500, textAlign = TextAlign.Center)
        if (action != null) TextButton(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) { Text(action) }
    }
}

// ── Account ─────────────────────────────────────────────────────────────────

@Composable
internal fun AccountSection(
    model: HomeViewModel,
    onOpenHoldings: () -> Unit,
    onOpenZerodha: () -> Unit,
    onOpenPaper: () -> Unit,
    onSignIn: () -> Unit,
) {
    val account by model.account.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth()) {
        HomeHeading("Account")
        val shown = account
        val card = Modifier.padding(horizontal = ScreenGutter)
        if (shown == null) {
            NfCard(card) { Quiet("Loading…") }
            return@Column
        }
        val held = shown.summary.holdings
        val note = accountNote(shown)
        val failed = shown.error != null
        if (held != null) {
            HoldingsCard(held, shown.atMillis, if (held.source == AccountSource.ZERODHA) onOpenZerodha else onOpenHoldings, card)
            note?.let {
                val below = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp)
                if (failed) CouldNotUpdate(below, it) else Quiet(it, below)
            }
        } else if (shown.signedIn) {
            NfCard(card, onClick = onOpenZerodha) {
                note?.let { if (failed) CouldNotUpdate(text = it) else Quiet(it) }
            }
        } else {
            NfCard(card) {
                Text(
                    "Sign in to Zerodha to see your holdings here. It is read only; nothing can be traded.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(onClick = onSignIn, modifier = Modifier.heightIn(min = 48.dp)) { Text("Sign in to Zerodha") }
                TextButton(onClick = onOpenHoldings, modifier = Modifier.heightIn(min = 48.dp)) { Text("Or add holdings by hand") }
            }
            note?.let { CouldNotUpdate(Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp), it) }
        }

        val funds = shown.summary.funds
        val positions = shown.summary.positions
        if (funds != null || positions != null) {
            // With no holdings card to say it, these say whose figures they are and from when.
            val from = shown.atMillis?.takeIf { held == null }?.let { "${AccountSource.ZERODHA.label} · ${asOf(it)}" }
            val cards: @Composable (Modifier) -> Unit = { each ->
                if (funds != null) SmallCard("Funds", money(funds), Color.Unspecified, "Free to trade", "Funds, ${spokenMoney(funds)} free to trade", from, onOpenZerodha, each)
                if (positions != null) {
                    val paper = positions.source == AccountSource.PAPER
                    PositionsCard(positions, from.takeIf { !paper }, if (paper) onOpenPaper else onOpenZerodha, each)
                }
            }
            val place = Modifier.fillMaxWidth().padding(start = ScreenGutter, end = ScreenGutter, top = 8.dp)
            if (largeText() || funds == null || positions == null) {
                Column(place, verticalArrangement = Arrangement.spacedBy(8.dp)) { cards(Modifier.fillMaxWidth()) }
            } else {
                Row(place, horizontalArrangement = Arrangement.spacedBy(8.dp)) { cards(Modifier.weight(1f)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HoldingsCard(held: HeldTotals, atMillis: Long?, onClick: () -> Unit, modifier: Modifier) {
    NfCard(modifier, onClick = onClick) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Figure("Invested", held.invested?.let { money(it) }, held.invested?.let { "Invested ${spokenMoney(it)}" } ?: "Invested not known")
            Figure("Current", held.current?.let { money(it) }, held.current?.let { "Current ${spokenMoney(it)}" } ?: "Current value not known")
            val pnl = held.pnl
            val percent = held.percent
            val color = pnl?.let { moveColor(it, 0) } ?: Color.Unspecified
            Figure(
                "Holdings P&L",
                pnl?.let { money(it, signed = true) },
                if (pnl == null) "Holdings profit and loss not known"
                else "Holdings ${if (pnl < 0) "loss" else "profit"} ${spokenMoney(kotlin.math.abs(pnl))}" + (percent?.let { ", ${spokenMove(it)}" } ?: ""),
                color,
                percent?.let { formatMove(it) },
                end = true,
            )
        }
        val from = buildString {
            append(held.source.label)
            if (held.source == AccountSource.PAPER) append(", before charges")
            if (atMillis != null) append(" · ${asOf(atMillis)}")
        }
        Quiet(from, Modifier.padding(top = 10.dp))
        captions(held).forEach { Quiet(it, Modifier.padding(top = 2.dp)) }
    }
}

@Composable
private fun Figure(label: String, value: String?, spoken: String, color: Color = Color.Unspecified, under: String? = null, end: Boolean = false) {
    Column(Modifier.clearAndSetSemantics { contentDescription = spoken }, horizontalAlignment = if (end) Alignment.End else Alignment.Start) {
        Quiet(label)
        Text(value ?: "—", style = NumStyle.copy(fontSize = 18.sp, lineHeight = 24.sp), color = color)
        if (under != null) Text(under, style = NumStyle, color = color)
    }
}

@Composable
private fun PositionsCard(positions: OpenPositions, from: String?, onClick: () -> Unit, modifier: Modifier) {
    val paper = positions.source == AccountSource.PAPER
    val pnl = positions.openPnl
    val count = "${positions.count} open" + (if (paper) ", before charges" else "") + (if (positions.partial) ", old prices" else "")
    val title = if (paper) "Paper trading P&L" else "Open positions P&L"
    val day = if (positions.dayIsToday) "Today" else "Last session"
    SmallCard(
        title,
        pnl?.let { money(it, signed = true) } ?: "—",
        pnl?.let { moveColor(it, 0) } ?: Color.Unspecified,
        count,
        "$title, " + spokenPnl(pnl) + ", $count" + (if (paper) "" else ", ${day.lowercase()} ${spokenPnl(positions.dayPnl)}"),
        from,
        onClick,
        modifier,
        // Paper trades have no figure for the day.
        today = if (paper) null else "$day " + (positions.dayPnl?.let { money(it, signed = true) } ?: "not known"),
        todayColor = positions.dayPnl?.let { moveColor(it, 0) } ?: Color.Unspecified,
    )
}

private fun spokenPnl(v: Double?) =
    v?.let { "${if (it < 0) "loss" else "profit"} ${spokenMoney(kotlin.math.abs(it))}" } ?: "not known"

@Composable
private fun SmallCard(
    title: String, value: String, color: Color, under: String, spoken: String, from: String?, onClick: () -> Unit, modifier: Modifier,
    today: String? = null, todayColor: Color = Color.Unspecified,
) {
    NfCard(modifier, onClick = onClick) {
        Column(Modifier.clearAndSetSemantics { contentDescription = listOfNotNull(spoken, from).joinToString(", ") }) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(value, style = NumStyle.copy(fontSize = 16.sp, lineHeight = 22.sp), color = color, modifier = Modifier.padding(top = 6.dp))
            Quiet(under)
            today?.let { Text(it, style = NumStyle, color = todayColor, modifier = Modifier.padding(top = 4.dp)) }
            from?.let { Quiet(it) }
        }
    }
}

// ── Lists ───────────────────────────────────────────────────────────────────

@Composable
internal fun ListsSection(
    model: HomeViewModel,
    layout: HomeLayout,
    onOpenStock: (String) -> Unit,
    onOpenScans: () -> Unit,
    onCustomise: () -> Unit,
) {
    val tabs = layout.shownLists()
    val selected by model.selectedList.collectAsStateWithLifecycle()
    val state by model.list.collectAsStateWithLifecycle()
    val named by model.named.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        val chosen = selected
        if (chosen == null || tabs.isEmpty()) {
            HomeHeading("Lists")
            Notice("All lists are switched off.", "Customise", onCustomise)
            return@Column
        }
        TabStrip(tabs.map { it.label }, tabs.indexOf(chosen).coerceAtLeast(0)) { model.selectList(tabs[it]) }
        NfCard(Modifier.padding(start = ScreenGutter, end = ScreenGutter, top = 8.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            Quiet(chosen.about, Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            val shown = state?.takeIf { it.list == chosen }
            // Said once: by the line in place of the rows when there are none.
            val nothing = shown != null && (shown.universe == 0 || (shown.considered == 0 && !chosen.fromPages))
            val unread = shown != null && nothing && (shown.unreachable || (shown.failed && shown.universe == 0))
            if (shown?.failed == true && !unread) CouldNotUpdate(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            val deleted = shown?.listDeleted == true
            if (deleted) Quiet(deletedListNotice(), Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite })
            val drawn = if (deleted) HomeUniverse.DEFAULT else layout.shownUniverse
            when {
                shown == null -> Notice("Loading…")
                unread -> Notice(PULL_AGAIN)
                shown.universe == 0 -> Notice(
                    if (drawn is HomeUniverse.Index) "Loading…" else "No stocks in ${universeLabel(drawn, named)} yet.",
                )
                shown.tooFewPages -> Notice(
                    "Too few company pages are saved to make this list: ${shown.considered} of ${shown.universe}. " +
                        "Pages are saved as you open stocks and run scans.",
                    "Open Scans",
                    onOpenScans,
                )
                shown.considered == 0 && !chosen.fromPages -> Notice("Waiting for prices…")
                shown.rows.isEmpty() -> Notice("No stocks match now.")
                else -> shown.rows.forEach { row ->
                    StockRow(row) { onOpenStock(row.symbol) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
            ListFooter(shown, universeLabel(drawn, named))
        }
    }
}

@Composable
internal fun TabStrip(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    // Scrolled mostly under the header, what is left is the underline alone, which reads as a stray
    // line below the title: the strip goes with its labels.
    var cut by remember { mutableStateOf(false) }
    PrimaryScrollableTabRow(
        modifier = Modifier
            .onGloballyPositioned {
                val seen = it.boundsInWindow()
                cut = seen.top > it.positionInWindow().y && seen.height < it.size.height / 2f
            }
            .graphicsLayer { alpha = if (cut) 0f else 1f },
        selectedTabIndex = selected,
        edgePadding = ScreenGutter,
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        labels.forEachIndexed { i, label ->
            Tab(
                selected = i == selected,
                onClick = { onSelect(i) },
                modifier = Modifier.heightIn(min = 48.dp),
                selectedContentColor = MaterialTheme.colorScheme.primary,
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                text = { Text(label, maxLines = 1) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StockRow(row: HomeRow, onClick: () -> Unit) {
    val percent = row.changePercent
    val color = percent?.let { moveColor(it) } ?: MaterialTheme.colorScheme.onSurface
    val spoken = listOfNotNull(
        row.symbol,
        row.last?.let { "${price(it)} rupees" } ?: "price not available",
        percent?.let { spokenMove(it) },
    ).joinToString(", ") + (row.spark?.let { ". ${it.description}" } ?: "")
    val large = largeText()
    val pin = pinAction(HomePins.stock(row.symbol))
    var menu by rememberSaveable(row.symbol) { mutableStateOf(false) }
    Box(
        Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClickLabel = "Open ${row.symbol}",
                onLongClickLabel = pin?.let { "Shortcut options" },
                onLongClick = pin?.let { { menu = true } },
                onClick = onClick,
            )
            .semantics { contentDescription = spoken },
    ) {
        Column(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp).clearAndSetSemantics { }) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(row.symbol, style = MaterialTheme.typography.titleSmall, maxLines = if (large) 2 else 1, overflow = TextOverflow.Ellipsis)
                    Quiet("NSE")
                }
                if (!large) {
                    val line = Modifier.width(92.dp).height(34.dp)
                    row.spark?.let { SparklineView(it, line) } ?: Box(line)
                }
                Column(Modifier.padding(start = 12.dp).then(if (large) Modifier else Modifier.width(96.dp)), horizontalAlignment = Alignment.End) {
                    Text(row.last?.let { price(it) } ?: "—", style = NumStyle.copy(fontSize = 14.sp, lineHeight = 20.sp), color = color)
                    Text(percent?.let { formatMove(it) } ?: "—", style = NumStyle, color = if (percent == null) Chalk500 else color)
                }
            }
            if (large) row.spark?.let { SparklineView(it, Modifier.padding(top = 6.dp).fillMaxWidth().height(40.dp)) }
        }
        pin?.let {
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(it.label) }, onClick = { menu = false; it.toggle() })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ListFooter(state: HomeListState?, universe: String) {
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        // The trend is only spoken of when a line is drawn.
        val trend = "Five-day trend".takeIf { state?.takeIf { !it.tooFewPages }?.rows?.any { row -> row.spark != null } == true }
        Quiet(listOfNotNull(trend, state?.asOfMillis?.let { asOf(it) }).joinToString(" · "))
        val coverage = state?.takeIf { it.universe > 0 }?.let { " · ${it.considered} of ${it.universe}" } ?: ""
        Quiet(universe + coverage)
    }
}

private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.US)

/** "as of 14:05" today, else "as of 26 Dec". */
internal fun asOf(millis: Long, now: Long = System.currentTimeMillis()): String {
    val at = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE)
    return "as of " + if (at.toLocalDate() == eventDay(now)) TIME.format(at) else DAY.format(at)
}

// ── Calendars ───────────────────────────────────────────────────────────────

private const val EVENT_ROWS = 5

private fun HomeEvent.label() = when (this) {
    HomeEvent.IPOS -> "IPOs"
    HomeEvent.EARNINGS -> "Earnings"
    HomeEvent.ECONOMY -> "Economic"
    HomeEvent.DIVIDENDS -> "Dividends"
}

@Composable
internal fun EventsSection(
    model: HomeViewModel,
    layout: HomeLayout,
    onOpenStock: (String) -> Unit,
    onOpenIpo: (Int, String) -> Unit,
    onOpenIpos: () -> Unit,
    onOpenCalendar: () -> Unit,
    /** Brings the top of this section to the top of the page. */
    onShow: suspend () -> Unit,
) {
    val tabs = layout.shownEvents
    if (tabs.isEmpty()) return
    var chosen by rememberSaveable { mutableStateOf("") }
    val tab = tabs.firstOrNull { it.id == chosen } ?: tabs.first()
    val today = eventDay(System.currentTimeMillis())
    // Set by a tap, so that a tab restored or first shown does not move the page.
    var tapped by remember { mutableStateOf(0) }
    var filled by remember(tab) { mutableStateOf(false) }
    // Again once the tab's rows arrive: a short page cannot be scrolled far enough before.
    LaunchedEffect(tapped, filled) { if (tapped > 0) onShow() }
    Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        TabStrip(tabs.map { it.label() }, tabs.indexOf(tab)) { chosen = tabs[it].id; tapped++ }
        NfCard(Modifier.padding(start = ScreenGutter, end = ScreenGutter, top = 8.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            when (tab) {
                HomeEvent.IPOS -> {
                    val read by model.ipos.collectAsStateWithLifecycle()
                    if (read.failed) CouldNotUpdate(Modifier.padding(start = 16.dp, top = 8.dp))
                    val listings = read.value?.listings
                    filled = listings != null
                    if (listings == null) {
                        Notice("IPO details are not available yet.")
                    } else {
                        val groups = ipoGroups(listings, today)
                        Group("Today", groups.today) { IpoRow(it, today) { onOpenIpo(it.id, it.name) } }
                        Group("Upcoming", groups.upcoming) { IpoRow(it, today) { onOpenIpo(it.id, it.name) } }
                    }
                    More("All IPOs", onOpenIpos)
                }
                HomeEvent.EARNINGS -> {
                    val read by model.earnings.collectAsStateWithLifecycle()
                    if (read.failed) CouldNotUpdate(Modifier.padding(start = 16.dp, top = 8.dp))
                    val all = read.value
                    filled = all != null
                    if (all == null) {
                        Notice("Loading…")
                    } else {
                        val groups = eventGroups(all, today)
                        Group("Today", groups.today) { EventRow(it.symbol, it.title, it) { onOpenStock(it.symbol) } }
                        Group("Upcoming", groups.upcoming) { EventRow(it.symbol, it.title, it) { onOpenStock(it.symbol) } }
                    }
                    More("Open calendar", onOpenCalendar)
                }
                HomeEvent.ECONOMY -> {
                    val events by model.economy.collectAsStateWithLifecycle()
                    val all = events
                    filled = all != null
                    if (all == null) {
                        Notice("Loading…")
                    } else {
                        val groups = eventGroups(all, today)
                        Group("Today", groups.today) { EventRow(it.title, null, it, onOpenCalendar) }
                        Group("Upcoming", groups.upcoming) { EventRow(it.title, null, it, onOpenCalendar) }
                    }
                    Quiet("Expected dates only, without figures.", Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                    More("Open calendar", onOpenCalendar)
                }
                HomeEvent.DIVIDENDS -> {
                    val read by model.dividends.collectAsStateWithLifecycle()
                    if (read.failed) CouldNotUpdate(Modifier.padding(start = 16.dp, top = 8.dp))
                    val due = read.value
                    filled = due != null
                    when {
                        due == null -> Notice("Loading…")
                        due.noHoldings -> Notice("Add your holdings to see when they go ex-dividend.")
                        else -> {
                            // An unfinished history cannot say nothing is due.
                            if (due.rows.isNotEmpty() || !due.incomplete) {
                                Group("Next ${HomeDividends.DAYS} days", due.rows) { row -> DividendRow(row) { onOpenStock(row.symbol) } }
                            }
                            if (due.incomplete) {
                                Quiet("Dividend history is still being collected, so this list may be missing some.", Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
                            }
                        }
                    }
                    More("Open calendar", onOpenCalendar)
                }
            }
        }
    }
}

@Composable
private fun DividendRow(row: HomeDividend, onClick: () -> Unit) {
    val atLeast = if (row.atLeast) "at least " else ""
    val amount = row.perShare?.let { "$atLeast₹${String.format(Locale.US, "%.2f", it).trimEnd('0').trimEnd('.')} a share" } ?: "amount not stated"
    val total = row.perShare?.let { each ->
        row.shares?.let { "$atLeast₹${String.format(Locale.US, "%,.0f", each * it)} on ${String.format(Locale.US, "%,.0f", it)} ${if (it == 1.0) "share" else "shares"}" }
    }
    DetailRow(row.symbol, listOfNotNull("ex ${DAY.format(row.exDate)}", amount, total).joinToString(" · "), onClick)
}

@Composable
private fun <T> Group(title: String, items: List<T>, row: @Composable (T) -> Unit) {
    Text(
        "$title (${items.size})",
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp).semantics { heading() },
    )
    if (items.isEmpty()) Quiet("Nothing ${if (title == "Today") "today" else "announced"}.", Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    items.take(EVENT_ROWS).forEach {
        row(it)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(horizontal = 16.dp))
    }
    if (items.size > EVENT_ROWS) Quiet("and ${items.size - EVENT_ROWS} more", Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
}

@Composable
private fun More(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.padding(horizontal = 8.dp).heightIn(min = 48.dp)) { Text(label) }
}

@Composable
private fun DetailRow(title: String, under: String, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Quiet(under)
    }
}

@Composable
private fun IpoRow(ipo: IpoListing, today: LocalDate, onClick: () -> Unit) {
    val close = ipo.close
    val open = ipo.open
    val date = when {
        ipo.listing == today -> "Lists today"
        close == today -> "Closes today"
        open != null && open > today -> "Opens ${DAY.format(open)}"
        close != null && close >= today -> "Closes ${DAY.format(close)}"
        else -> ipo.status.label
    }
    DetailRow(ipo.name, listOfNotNull(date, ipo.board.label, ipo.price?.let { "₹${price(it)}" }).joinToString(" · "), onClick)
}

@Composable
private fun EventRow(title: String, detail: String?, event: UpcomingEvent, onClick: () -> Unit) {
    DetailRow(title, listOfNotNull(DAY.format(eventDay(event.dateMillis)), detail).joinToString(" · "), onClick)
}
