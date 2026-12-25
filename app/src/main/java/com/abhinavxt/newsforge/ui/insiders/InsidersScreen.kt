package com.abhinavxt.newsforge.ui.insiders

import com.abhinavxt.newsforge.ui.components.PullFill
import com.abhinavxt.newsforge.ui.components.NfPullToRefresh
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.filings.InsiderTrade
import com.abhinavxt.newsforge.core.filings.SastDeal
import com.abhinavxt.newsforge.data.InsiderBook
import com.abhinavxt.newsforge.data.MarketExtrasRepository
import com.abhinavxt.newsforge.data.NewsRepository
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.theme.CatPolicy
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class InsiderTab(val label: String) { TRADES("Insider trades"), SAST("Big holders"), ACTIONS("Actions"), PLEDGES("Pledges") }

data class InsidersUiState(
    val loading: Boolean = true,
    val tab: InsiderTab = InsiderTab.TRADES,
    val followed: Set<String> = emptySet(),
    val book: InsiderBook? = null,
    /** Dividends, splits, bonuses and buybacks with a date ahead, from the calendar. */
    val actions: List<UpcomingEvent> = emptyList(),
    /** Takeover-code deals in every stock, not only followed ones. */
    val allMarket: Boolean = false,
)

class InsidersViewModel(
    private val extras: MarketExtrasRepository,
    private val news: NewsRepository,
) : ViewModel() {

    private val state = MutableStateFlow(InsidersUiState())
    val uiState: StateFlow<InsidersUiState> = state.asStateFlow()

    init {
        refresh()
        viewModelScope.launch {
            news.upcomingEvents().collect { events ->
                state.update { s ->
                    s.copy(actions = events.filter { it.type == EventType.DIVIDEND || it.type == EventType.CORPORATE_ACTION }.sortedBy { it.dateMillis })
                }
            }
        }
    }

    fun setTab(tab: InsiderTab) = state.update { it.copy(tab = tab) }

    fun toggleAllMarket() = state.update { it.copy(allMarket = !it.allMarket) }

    fun refresh() {
        viewModelScope.launch {
            state.update { it.copy(loading = true) }
            val followed = news.watchlist().first().map { it.uppercase(Locale.US) }.toSet()
            val book = try {
                extras.insiderBook(followed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            state.update { it.copy(loading = false, followed = followed, book = book ?: it.book) }
        }
    }

    companion object {
        fun factory(extras: MarketExtrasRepository, news: NewsRepository): ViewModelProvider.Factory =
            viewModelFactory { initializer { InsidersViewModel(extras, news) } }
    }
}

/**
 * What the people closest to a company are doing with its shares: insider trades under
 * SEBI's PIT rules, substantial stakes under the takeover code, promoter pledges, and the
 * dividends, splits and buybacks coming up.
 */
@Composable
fun InsidersScreen(
    state: InsidersUiState,
    onSetTab: (InsiderTab) -> Unit,
    onToggleAllMarket: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSymbol: (String) -> Unit,
    onOpenLink: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val book = state.book
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                ScreenHeader(
                    title = "Insiders & actions",
                    subtitle = if (state.followed.isEmpty()) "Follow stocks to track their insiders" else "${state.followed.size} followed stocks · last 90 days",
                    onBack = onBack,
                    actions = { IconCircleButton(R.drawable.ic_refresh, "Refresh", onClick = onRefresh) },
                )
            }
        },
    ) { padding ->
        NfPullToRefresh(state.loading, onRefresh, Modifier.padding(padding)) {
            Column(Modifier.fillMaxSize()) {
                ChipStrip {
                    for (t in InsiderTab.entries) NfChip(t.label, selected = state.tab == t, onClick = { onSetTab(t) })
                }
                when (state.tab) {
                    InsiderTab.TRADES -> TradesList(book, state.followed.isEmpty(), onOpenSymbol, onOpenLink)
                    InsiderTab.SAST -> SastList(book, state.followed, state.allMarket, onToggleAllMarket, onOpenSymbol, onOpenLink)
                    InsiderTab.ACTIONS -> ActionsList(state.actions, state.followed, onOpenSymbol)
                    InsiderTab.PLEDGES -> PledgeList(book, onOpenSymbol)
                }
            }
        }
    }
}

@Composable
private fun TradesList(book: InsiderBook?, noneFollowed: Boolean, onOpenSymbol: (String) -> Unit, onOpenLink: (String) -> Unit) {
    val trades = book?.trades.orEmpty()
    if (trades.isEmpty() && book?.unread.isNullOrEmpty()) {
        PullFill {
            EmptyState(
                icon = R.drawable.ic_research,
                title = if (noneFollowed) "Nothing followed yet" else "No insider trades in 90 days",
                body = "Insider trades are filed with NSE within two trading days. Promoters buying in the open market is the one worth noticing.",
            )
        }
        return
    }
    val net = trades.filter { it.promoter && it.buy != null && it.valueRupees != null }
        .groupBy { it.symbol }
        .mapValues { (_, list) -> list.sumOf { if (it.buy == true) it.valueRupees!! else -it.valueRupees!! } }
        .filterValues { kotlin.math.abs(it) >= 1e5 }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        if (net.isNotEmpty()) {
            item(key = "net-title") { SectionTitle("Promoters, net", count = net.size) }
            items(net.entries.sortedByDescending { it.value }, key = { "net-${it.key}" }) { (symbol, value) ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.TextButton(onClick = { onOpenSymbol(symbol) }) {
                        Text(symbol, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        (if (value >= 0) "bought " else "sold ") + crore(kotlin.math.abs(value)),
                        style = NumStyle,
                        color = if (value >= 0) QuoteUp else QuoteDown,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        item(key = "trades-title") { SectionTitle("Disclosures", count = trades.size) }
        // No keys on filings: one can list the same person and share count twice, and a repeated key crashes the list.
        items(trades) { t -> TradeCard(t, onOpenSymbol, onOpenLink) }
        val unread = book?.unread.orEmpty()
        if (unread.isNotEmpty()) {
            item(key = "unread-title") { SectionTitle("Not opened", count = unread.size) }
            item(key = "unread-note") {
                Text(
                    "Older disclosures, listed with their filing. Tap to read on NSE.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Chalk500,
                    modifier = Modifier.padding(horizontal = ScreenGutter),
                )
            }
            items(unread.take(40)) { f ->
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), onClick = { f.htmlUrl?.let(onOpenLink) }) {
                    Text("${f.symbol} · ${f.regulation}", style = MaterialTheme.typography.bodyMedium)
                    Eyebrow(when_(f.filedAtMillis))
                }
            }
        }
    }
}

@Composable
internal fun TradeCard(t: InsiderTrade, onOpenSymbol: (String) -> Unit, onOpenLink: (String) -> Unit) {
    val colour = when (t.buy) {
        true -> QuoteUp
        false -> QuoteDown
        null -> Chalk500
    }
    NfCard(
        Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
        onClick = { t.link?.let(onOpenLink) ?: onOpenSymbol(t.symbol) },
        rail = colour,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t.symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (t.promoter) Pill("Promoter", color = CatPolicy)
        }
        Text("${t.person} · ${t.category}", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            buildString {
                append(t.transaction.ifBlank { "Transfer" })
                t.shares?.let { append(" %,d shares".format(Locale.US, it)) }
                t.valueRupees?.let { append(" · ${crore(it)}") }
                t.holdingAfterPercent?.let { append(" · holds %.2f%% after".format(Locale.US, it)) }
            },
            style = NumStyle,
            color = colour,
        )
        Eyebrow(listOfNotNull(t.mode.takeIf { it.isNotBlank() }, t.tradeDate?.let { "traded $it" }, "filed " + when_(t.filedAtMillis)).joinToString(" · "))
    }
}

@Composable
private fun SastList(
    book: InsiderBook?,
    followed: Set<String>,
    all: Boolean,
    onToggleAll: () -> Unit,
    onOpenSymbol: (String) -> Unit,
    onOpenLink: (String) -> Unit,
) {
    val deals = book?.sast.orEmpty().filter { all || it.symbol in followed }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "toggle") {
            ChipStrip {
                NfChip("Followed only", selected = !all, onClick = { if (all) onToggleAll() })
                NfChip("Whole market", selected = all, onClick = { if (!all) onToggleAll() })
            }
        }
        item(key = "note") {
            Text(
                "Anyone crossing 5% of a company, and every 2% move after, files under the takeover code. Funds building a stake show up here before the shareholding pattern does.",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
            )
        }
        if (deals.isEmpty()) {
            item(key = "empty") {
                Text(
                    if (all) "No filings in the last 30 days." else "None of your stocks in the last 30 days. Try the whole market.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Chalk500,
                    modifier = Modifier.padding(ScreenGutter),
                )
            }
        }
        items(deals.take(150)) { d -> SastCard(d, onOpenSymbol, onOpenLink) }
    }
}

@Composable
internal fun SastCard(d: SastDeal, onOpenSymbol: (String) -> Unit, onOpenLink: (String) -> Unit) {
    val colour = if (d.acquisition) QuoteUp else QuoteDown
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = { onOpenSymbol(d.symbol) }, rail = colour) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(d.symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (d.promoter) Pill("Promoter", color = CatPolicy)
        }
        Text(d.acquirer, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            buildString {
                append(if (d.acquisition) "Acquired" else "Sold")
                d.shares?.let { append(" %,d".format(Locale.US, it)) }
                d.changePercent?.let { append(" (%.2f%%)".format(Locale.US, it)) }
                d.afterPercent?.let { append(" · now %.2f%%".format(Locale.US, it)) }
            },
            style = NumStyle,
            color = colour,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Eyebrow(listOfNotNull(d.mode.takeIf { it.isNotBlank() }, when_(d.filedAtMillis)).joinToString(" · "), Modifier.weight(1f))
            d.link?.let { link -> androidx.compose.material3.TextButton(onClick = { onOpenLink(link) }) { Text("Filing") } }
        }
    }
}

@Composable
private fun ActionsList(actions: List<UpcomingEvent>, followed: Set<String>, onOpenSymbol: (String) -> Unit) {
    val sorted = actions.sortedWith(compareByDescending<UpcomingEvent> { it.symbol.uppercase(Locale.US) in followed }.thenBy { it.dateMillis })
    if (sorted.isEmpty()) {
        PullFill { EmptyState(icon = R.drawable.ic_calendar, title = "No corporate actions ahead", body = "Dividends, splits, bonuses and buybacks arrive from NSE's corporate-actions feed.") }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "note") {
            Text(
                "Buy before the ex-date to get the dividend or bonus; the price drops by about the dividend on it.",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
            )
        }
        items(sorted, key = { it.id }) { e ->
            NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = { if (e.symbol.isNotBlank()) onOpenSymbol(e.symbol) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(e.symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    if (e.symbol.uppercase(Locale.US) in followed) Pill("Following", color = CatPolicy)
                }
                Text(e.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Eyebrow("${e.type.label} · ${DATE.format(Instant.ofEpochMilli(e.dateMillis))}")
            }
        }
    }
}

@Composable
private fun PledgeList(book: InsiderBook?, onOpenSymbol: (String) -> Unit) {
    val rows = book?.pledges.orEmpty().entries.sortedByDescending { it.value.pledgedPercent ?: 0.0 }
    if (rows.isEmpty()) {
        PullFill { EmptyState(icon = R.drawable.ic_research, title = "No pledge data", body = "Follow stocks to see how much of their promoters' holding is pledged.") }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "note") {
            Text(
                "Pledged shares can be sold by the lender if the price falls far enough, which can turn a fall into a rout. Above 25% of the promoters' stake deserves a look.",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
            )
        }
        items(rows, key = { "p-${it.key}" }) { (symbol, p) ->
            val pledged = p.pledgedPercent ?: 0.0
            Row(
                Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    androidx.compose.material3.TextButton(onClick = { onOpenSymbol(symbol) }) { Text(symbol, fontWeight = FontWeight.Bold) }
                    Eyebrow(
                        listOfNotNull(
                            p.promoterHoldingPercent?.let { "promoters hold %.1f%%".format(Locale.US, it) },
                            p.asOf?.let { "as of $it" },
                        ).joinToString(" · "),
                    )
                }
                Text(
                    "%.1f%% pledged".format(Locale.US, pledged),
                    style = NumStyle,
                    color = when {
                        pledged >= 25 -> QuoteDown
                        pledged > 0 -> CatPolicy
                        else -> QuoteUp
                    },
                )
            }
        }
    }
}

private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US).withZone(ZoneId.of("Asia/Kolkata"))
private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.US).withZone(ZoneId.of("Asia/Kolkata"))

private fun when_(millis: Long?): String = millis?.let { STAMP.format(Instant.ofEpochMilli(it)) } ?: "date unknown"

private fun crore(v: Double): String = when {
    v >= 1e7 -> "₹%.2f Cr".format(Locale.US, v / 1e7)
    v >= 1e5 -> "₹%.1f L".format(Locale.US, v / 1e5)
    else -> "₹%,.0f".format(Locale.US, v)
}
