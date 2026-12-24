package com.abhinavxt.newsforge.ui.symbol

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.desk.DeskSignal
import com.abhinavxt.newsforge.core.desk.Dossier
import com.abhinavxt.newsforge.core.desk.DossierCard
import com.abhinavxt.newsforge.core.plan.TradePlan
import com.abhinavxt.newsforge.core.rank.MarketSchedule
import com.abhinavxt.newsforge.data.DeskAnswer
import com.abhinavxt.newsforge.data.DeskRepository
import com.abhinavxt.newsforge.data.TickerForgeApi
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.CatPolicy
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Hairline
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DeskDossierState(
    /** False when no API address and token are saved: the section explains, once. */
    val configured: Boolean = false,
    val loading: Boolean = false,
    val dossier: Dossier? = null,
    val error: String? = null,
    /** Events the desk pushed about this company over ntfy, newest first. */
    val signals: List<DeskSignal> = emptyList(),
    /** The outcome of the last thing the reader asked the desk to do. */
    val message: String? = null,
    val busy: Boolean = false,
)

/**
 * The company page's line to TickerForge.
 *
 * Two sources, and the section works with either. Desk events come over ntfy and are
 * already stored, so they show with no API at all. The dossier — valuation, results,
 * levels, strategy stance, insider trades, armed alerts — needs the HTTP API and is asked
 * for once when the page opens.
 *
 * While the page is open in market hours it also asks the desk for this one quote every
 * [LIVE_QUOTE_MS], so the price at the top of the page is Kite's rather than the
 * exchange's delayed one.
 */
class DeskDossierViewModel(
    private val api: TickerForgeApi,
    private val deskRepository: DeskRepository,
    private val symbol: String,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val remote = MutableStateFlow(DeskDossierState(configured = api.isConfigured))

    val state: StateFlow<DeskDossierState> = combine(
        remote,
        deskRepository.signals(symbol).catch { emit(emptyList()) },
    ) { r, signals -> r.copy(signals = signals) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), remote.value)

    init {
        refresh()
        viewModelScope.launch {
            while (true) {
                if (api.isConfigured && MarketSchedule.isSessionActive(clock())) {
                    (api.quotes(listOf(symbol)) as? DeskAnswer.Ok)?.value
                        ?.takeIf { it.isNotBlank() }
                        ?.let { runCatching { deskRepository.storeApiQuotes(it) } }
                }
                delay(LIVE_QUOTE_MS)
            }
        }
    }

    fun refresh() {
        if (!api.isConfigured) {
            remote.value = remote.value.copy(configured = false)
            return
        }
        remote.value = remote.value.copy(configured = true, loading = true, error = null)
        viewModelScope.launch {
            remote.value = when (val answer = api.dossier(symbol)) {
                is DeskAnswer.Ok -> remote.value.copy(loading = false, dossier = answer.value, error = null)
                is DeskAnswer.Failed -> remote.value.copy(loading = false, error = answer.message)
                DeskAnswer.NotConfigured -> remote.value.copy(loading = false, configured = false)
            }
        }
    }

    fun addAlert(condition: String) = act {
        when (val a = api.addAlert(symbol, condition.trim())) {
            is DeskAnswer.Ok -> "Armed on the desk: ${a.value}".also { reloadQuietly() }
            is DeskAnswer.Failed -> a.message
            DeskAnswer.NotConfigured -> NOT_CONNECTED
        }
    }

    fun removeAlert(id: Long) = act {
        when (val a = api.removeAlert(id)) {
            is DeskAnswer.Ok -> "Alert removed".also { reloadQuietly() }
            is DeskAnswer.Failed -> a.message
            DeskAnswer.NotConfigured -> NOT_CONNECTED
        }
    }

    /** Logs the planner's trade in the desk's journal, where its R and stats live. */
    fun logTrade(plan: TradePlan, setup: String) = act {
        when (val a = api.logTrade(symbol, plan.long, plan.entry, plan.stop, plan.quantity, tag = setup)) {
            is DeskAnswer.Ok -> buildString {
                append("Logged on the desk as #${a.value.tradeId}")
                if (a.value.warnings.isNotEmpty()) {
                    append(" · checklist: ")
                    append(a.value.warnings.joinToString(", "))
                }
            }.also { reloadQuietly() }
            is DeskAnswer.Failed -> "Desk journal: ${a.message}"
            DeskAnswer.NotConfigured -> null
        }
    }

    fun clearMessage() {
        remote.value = remote.value.copy(message = null)
    }

    private fun act(block: suspend () -> String?) {
        remote.value = remote.value.copy(busy = true, message = null)
        viewModelScope.launch {
            val message = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: "That did not work"
            }
            remote.value = remote.value.copy(busy = false, message = message)
        }
    }

    private suspend fun reloadQuietly() {
        (api.dossier(symbol) as? DeskAnswer.Ok)?.let { remote.value = remote.value.copy(dossier = it.value) }
    }

    companion object {
        const val LIVE_QUOTE_MS = 30_000L
        private const val NOT_CONNECTED = "Connect the TickerForge API in Settings first"

        fun factory(api: TickerForgeApi, deskRepository: DeskRepository, symbol: String): ViewModelProvider.Factory =
            viewModelFactory { initializer { DeskDossierViewModel(api, deskRepository, symbol) } }
    }
}

// ---------------------------------------------------------------------- UI

/**
 * The section, as items for the company page's list. Draws nothing at all when there is
 * nothing to say: no API, and no events pushed about this company.
 */
fun LazyListScope.tickerForgeItems(
    state: DeskDossierState,
    onRefresh: () -> Unit,
    onAddAlert: (String) -> Unit,
    onRemoveAlert: (Long) -> Unit,
    onDismissMessage: () -> Unit,
) {
    val dossier = state.dossier
    if (!state.configured && state.signals.isEmpty()) return

    item(key = "tf-title") {
        SectionTitle(
            title = "TickerForge",
            accent = if (dossier?.session == true) QuoteUp else Chalk500,
            trailing = if (state.configured) {
                {
                    if (state.loading) {
                        Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        }
                    } else {
                        Text(
                            "Refresh",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onRefresh)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            } else null,
        )
    }

    state.message?.let { message ->
        item(key = "tf-message") {
            NfCard(
                modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
                onClick = onDismissMessage,
                rail = CatPolicy,
            ) {
                Text(message, style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    if (state.signals.isNotEmpty()) {
        item(key = "tf-signals") {
            DeskSignalsCard(state.signals.take(8), Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp))
        }
    }

    if (state.configured) {
        state.error?.let { error ->
            item(key = "tf-error") {
                NfCard(modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), rail = QuoteDown) {
                    Text(error, style = MaterialTheme.typography.bodySmall)
                    Text(
                        "News, the exchange's prices and the scores still work without the desk.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Chalk500,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
        if (dossier != null) {
            if (!dossier.session) {
                item(key = "tf-nosession") {
                    Text(
                        "The desk has no Kite session today, so live levels, confluence and " +
                            "strategy stance are missing. Log in on the Mac to fill them in.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Chalk500,
                        modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp),
                    )
                }
            }
            items(dossier.cards, key = { "tf-card-${it.id}" }) { card ->
                DossierCardView(card, Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp))
            }
            item(key = "tf-alerts") {
                DeskAlertsCard(
                    dossier = dossier,
                    busy = state.busy,
                    onAdd = onAddAlert,
                    onRemove = onRemoveAlert,
                    modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
                )
            }
            if (dossier.errors.isNotEmpty()) {
                item(key = "tf-errors") {
                    Text(
                        "Unavailable: " + dossier.errors.entries.joinToString(" · ") { "${it.key} (${it.value})" },
                        style = MaterialTheme.typography.labelSmall,
                        color = Chalk500,
                        modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

private fun toneColor(tone: DossierCard.Tone): Color = when (tone) {
    DossierCard.Tone.GOOD -> QuoteUp
    DossierCard.Tone.BAD -> QuoteDown
    DossierCard.Tone.WARN -> CatPolicy
    DossierCard.Tone.NEUTRAL -> Chalk500
}

@Composable
private fun DossierCardView(card: DossierCard, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable(card.id) { mutableStateOf(false) }
    val tone = toneColor(card.tone)
    val shown = if (expanded) card.rows else card.rows.take(COLLAPSED_ROWS)
    NfCard(
        modifier = modifier,
        rail = tone,
        onClick = if (card.rows.size > COLLAPSED_ROWS) ({ expanded = !expanded }) else null,
    ) {
        Eyebrow(card.title)
        card.headline?.let {
            Text(
                it,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (card.tone == DossierCard.Tone.NEUTRAL) MaterialTheme.colorScheme.onSurface else tone,
                modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
            )
        }
        shown.forEach { (label, value) -> KeyValue(label, value) }
        if (card.rows.size > COLLAPSED_ROWS) {
            Text(
                if (expanded) "Show less" else "Show all ${card.rows.size}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        card.note?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

private const val COLLAPSED_ROWS = 6

@Composable
internal fun DeskSignalsCard(
    signals: List<DeskSignal>,
    modifier: Modifier = Modifier,
    showSymbol: Boolean = false,
    onOpenSymbol: ((String) -> Unit)? = null,
) {
    val time = SimpleDateFormat("EEE HH:mm", androidx.compose.ui.platform.LocalConfiguration.current.locales[0])
    NfCard(modifier = modifier, rail = CatPolicy) {
        Eyebrow(if (showSymbol) "Desk signals" else "What the desk noticed")
        signals.forEach { s ->
            val color = when (s.tone) {
                1 -> QuoteUp
                -1 -> QuoteDown
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Row(
                Modifier.fillMaxWidth()
                    .then(if (onOpenSymbol != null) Modifier.clickable { onOpenSymbol(s.symbol) } else Modifier)
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Pill(s.source.label, color)
                Column(Modifier.weight(1f)) {
                    Text(
                        (if (showSymbol) "${s.symbol} · " else "") + s.text,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        listOfNotNull(
                            time.format(Date(s.atMillis)),
                            s.price?.let { String.format(Locale.US, "@ %,.2f", it) },
                            s.changePercent?.let { String.format(Locale.US, "%+.2f%%", it) },
                        ).joinToString(" · "),
                        style = NumStyle,
                        color = Chalk500,
                    )
                }
            }
        }
    }
}

@Composable
private fun DeskAlertsCard(
    dossier: Dossier,
    busy: Boolean,
    onAdd: (String) -> Unit,
    onRemove: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var condition by rememberSaveable(dossier.symbol) { mutableStateOf("") }
    NfCard(modifier = modifier, rail = MaterialTheme.colorScheme.primary) {
        Eyebrow("Alerts on the desk")
        Text(
            "Fire from Kite ticks on the Mac, with a chart, even when this phone is asleep.",
            style = MaterialTheme.typography.labelSmall,
            color = Chalk500,
            modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
        )
        if (dossier.alerts.isEmpty()) {
            Text("None armed.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
        }
        dossier.alerts.forEach { a ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(a.label, style = NumStyle, modifier = Modifier.weight(1f))
                Text(
                    "Remove",
                    style = MaterialTheme.typography.labelMedium,
                    color = QuoteDown,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = !busy) { onRemove(a.id) }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = condition,
                onValueChange = { condition = it },
                placeholder = { Text("> 412 · cross_vwap · rsi < 30", style = MaterialTheme.typography.bodySmall) },
                singleLine = true,
                textStyle = NumStyle,
                shape = RoundedCornerShape(9.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {
                    if (condition.isNotBlank()) { onAdd(condition); condition = "" }
                }),
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    unfocusedBorderColor = Color.Transparent,
                ),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            TonalButton(
                text = "Arm",
                enabled = condition.isNotBlank() && !busy,
                onClick = { onAdd(condition); condition = "" },
            )
        }
        if (dossier.trades.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().padding(vertical = 10.dp).background(Hairline).padding(top = 1.dp))
            Eyebrow("Open on the desk's journal")
            dossier.trades.forEach { t ->
                KeyValue(
                    "#${t.id} ${t.side} ×${t.quantity}",
                    buildString {
                        append(String.format(Locale.US, "%,.2f", t.entry))
                        t.stop?.let { append(String.format(Locale.US, " · SL %,.2f", it)) }
                        t.target?.let { append(String.format(Locale.US, " · T %,.2f", it)) }
                    },
                )
            }
        }
    }
}
