package com.abhinavxt.newsforge.ui.brief

import com.abhinavxt.newsforge.ui.components.AlertHealthLine
import com.abhinavxt.newsforge.ui.components.UpdatedAgo
import com.abhinavxt.newsforge.ui.components.PullFill
import com.abhinavxt.newsforge.ui.components.NfPullToRefresh
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.market.EveningWrap
import com.abhinavxt.newsforge.core.market.FocusStock
import com.abhinavxt.newsforge.core.market.MorningBrief
import com.abhinavxt.newsforge.core.market.MorningBriefs
import com.abhinavxt.newsforge.data.AssistantAnswer
import com.abhinavxt.newsforge.data.AssistantRepository
import com.abhinavxt.newsforge.data.ChatTurn
import com.abhinavxt.newsforge.data.MorningBriefRepository
import com.abhinavxt.newsforge.ui.components.ChangePill
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.format.DateTimeFormatter
import java.util.Locale

class MorningBriefViewModel(val briefs: MorningBriefRepository, private val assistant: AssistantRepository) : ViewModel() {
    private val loadingState = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = loadingState.asStateFlow()
    val apiKey: StateFlow<String> = assistant.apiKey
    val assistantModel = assistant.model

    /** The assistant's reading and the brief it was asked about; blank text while it is thinking. */
    private val deeperState = MutableStateFlow<Pair<Long, String>?>(null)
    val deeper: StateFlow<Pair<Long, String>?> = deeperState.asStateFlow()

    private val wrapState = MutableStateFlow<EveningWrap?>(null)
    val wrap: StateFlow<EveningWrap?> = wrapState.asStateFlow()

    fun load(force: Boolean) {
        if (loadingState.value) return
        loadingState.value = true
        viewModelScope.launch {
            try {
                wrapState.value = briefs.wrap()?.takeIf { !it.empty }
                briefs.build(force)
            } finally {
                loadingState.value = false
            }
        }
    }

    /** Only on a tap: each call is paid for with the reader's own key. */
    fun askAssistant(brief: MorningBrief) {
        deeperState.value = brief.builtAtMillis to ""
        viewModelScope.launch {
            val showHeld = assistant.maySendHoldings
            val answer = assistant.ask(listOf(ChatTurn(fromUser = true, text = QUESTION)), MorningBriefs.text(brief, showHeld), holdings = showHeld)
            deeperState.value = brief.builtAtMillis to when (answer) {
                is AssistantAnswer.Ok -> answer.text
                is AssistantAnswer.Failed -> answer.message
            }
        }
    }

    companion object {
        private const val QUESTION = "For each stock in this brief: in two or three short sentences, why it happened, " +
            "what it could cause next for the stock and for related companies, and what to watch today that would show which way it goes. " +
            "Start each with the ticker on its own line. Plain text, no markdown. Say so where the reason is not known."

        fun factory(briefs: MorningBriefRepository, assistant: AssistantRepository): ViewModelProvider.Factory =
            viewModelFactory { initializer { MorningBriefViewModel(briefs, assistant) } }
    }
}

private val DAY = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)

/** Which stocks to look at today, what happened, why, and what it could lead to. */
@Composable
fun MorningBriefScreen(
    model: MorningBriefViewModel,
    onOpenResearch: (String) -> Unit,
    onOpenLink: (String) -> Unit,
    onBack: () -> Unit,
) {
    val brief by model.briefs.brief.collectAsState()
    val loading by model.loading.collectAsState()
    val notify by model.briefs.notify.collectAsState()
    val wrapNotify by model.briefs.wrapNotify.collectAsState()
    val wrap by model.wrap.collectAsState()
    val deeper by model.deeper.collectAsState()
    val apiKey by model.apiKey.collectAsState()
    val assistant = model.assistantModel.collectAsState().value.service.label
    LaunchedEffect(Unit) { model.load(force = false) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(
                title = "Morning brief", subtitle = brief?.let { "For ${it.day.format(DAY)}" } ?: "What to focus on, and why", onBack = onBack,
                actions = { IconCircleButton(R.drawable.ic_refresh, "Refresh", onClick = { model.load(force = true) }) },
            )
        },
    ) { padding ->
        val b = brief
        NfPullToRefresh(loading, { model.load(force = true) }, Modifier.padding(padding)) {
            if (b == null && wrap == null && !loading) {
                PullFill {
                    EmptyState(
                        R.drawable.ic_today, "Nothing to build it from yet",
                        body = "Neither NSE's prices nor any news could be read. Check the connection and try again.",
                        actionLabel = "Try again", onAction = { model.load(force = true) },
                    )
                }
                return@NfPullToRefresh
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
                if (loading && b == null) item(key = "loading") { Note("Reading overnight news, prices and results due…") }
                wrap?.let { w -> item(key = "wrap") { WrapCard(w, onOpenResearch) } }
                if (b == null) return@LazyColumn
                item(key = "updated") { UpdatedAgo(b.builtAtMillis) }
                if (b.market.isNotEmpty()) item(key = "market") {
                    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp)) {
                        Eyebrow("The market")
                        b.market.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp)) }
                    }
                }
                item(key = "focus-title") { SectionTitle("Focus today", count = b.focus.size, accent = Accent) }
                if (b.focus.isEmpty()) item(key = "none") { Note("No stock in the Nifty 500 or on your lists has news, a big move or results that stand out.") }
                items(b.focus, key = { it.symbol }) { FocusCard(it, onOpenResearch, onOpenLink) }
                if (b.focus.isNotEmpty()) item(key = "claude") {
                    val answer = deeper?.takeIf { it.first == b.builtAtMillis }?.second
                    when {
                        answer == null && apiKey.isBlank() -> Note("Add a Claude or free Gemini key in Ask NewsForge to have each one reasoned through here.")
                        answer == null -> TonalButton(
                            "Ask $assistant what each could cause", { model.askAssistant(b) },
                            Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 8.dp), icon = R.drawable.ic_send,
                        )
                        answer.isEmpty() -> Note("$assistant is thinking it through…")
                        else -> NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp)) {
                            Eyebrow("$assistant's reading")
                            Text(answer, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
                item(key = "notify") {
                    AlertHealthLine()
                    NotifyRow("Notify me around 08:30 on trading days", notify, model.briefs::setNotify)
                    NotifyRow("And after 17:00 with how the day went", wrapNotify, model.briefs::setWrapNotify)
                }
                item(key = "foot") { Note("A list of what to look at, not what to buy. The chances come from 151 NSE stocks over two years.") }
            }
        }
    }
}

@Composable
private fun NotifyRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter + 2.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = onChange)
    }
}

/** How the session went against the morning's list. Shown from the close until midnight. */
@Composable
private fun WrapCard(w: EveningWrap, onOpenResearch: (String) -> Unit) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp)) {
        Eyebrow("How today went")
        w.indexChange?.let { Text("Nifty 500 %+.2f%%".format(Locale.US, it), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp)) }
        w.dayProfit?.let {
            Text("Your holdings %s ₹%,.0f".format(Locale.US, if (it >= 0) "made" else "lost", kotlin.math.abs(it)), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            if (w.unpriced.isNotEmpty()) Text("Not counted, no price: ${w.unpriced.joinToString()}", style = MaterialTheme.typography.labelSmall, color = Chalk500)
        }
        MoveRows("This morning's focus", w.focus, onOpenResearch)
        MoveRows("What you hold", w.held, onOpenResearch)
        if (w.next.isNotEmpty()) {
            Eyebrow("Due by the next session", Modifier.padding(top = 8.dp))
            w.next.take(5).forEach { Text("${it.symbol} · ${it.title}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 3.dp)) }
        }
    }
}

@Composable
private fun MoveRows(title: String, moves: List<Pair<String, Double>>, onOpenResearch: (String) -> Unit) {
    if (moves.isEmpty()) return
    Eyebrow(title, Modifier.padding(top = 8.dp))
    moves.take(6).forEach { (symbol, change) ->
        Row(Modifier.fillMaxWidth().clickable { onOpenResearch(symbol) }.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(symbol, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            ChangePill(change)
        }
    }
}

@Composable
private fun FocusCard(f: FocusStock, onOpenResearch: (String) -> Unit, onOpenLink: (String) -> Unit) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = { onOpenResearch(f.symbol) }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(f.symbol, style = NumStyle, fontWeight = FontWeight.Bold)
            f.change?.let { ChangePill(it) }
            if (f.held) Pill("You hold it", QuoteUp) else if (f.followed) Pill("Followed", Accent)
        }
        if (f.stories.isNotEmpty() || f.event != null) {
            Eyebrow("What happened", Modifier.padding(top = 8.dp))
            f.stories.forEach { StoryLink(it.title, "${it.category.label} · ${it.source}", { onOpenLink(it.link) }) }
            // A lone filing says more in its body than its headline.
            f.points.ifEmpty { listOfNotNull(f.stories.firstOrNull()?.let { s -> s.summary?.takeIf { it.isNotBlank() && !it.startsWith(s.title.take(40)) } }) }.forEach {
                Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
            f.event?.let { Text("${it.type.label} due: ${it.title}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
        }
        f.why?.let { why ->
            Eyebrow(if ((f.change ?: 0.0) < 0) "Why it fell" else "Why it rose", Modifier.padding(top = 8.dp))
            when {
                why.isNotEmpty() -> why.forEach { StoryLink(it.title, it.source, { onOpenLink(it.link) }) }
                f.stories.isNotEmpty() -> Text("Most likely the news above.", style = MaterialTheme.typography.bodySmall)
                else -> Text("No story explains it yet.", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (f.effects.isNotEmpty()) {
            Eyebrow("What it could lead to", Modifier.padding(top = 8.dp))
            f.effects.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 3.dp)) }
        }
    }
}

@Composable
private fun StoryLink(title: String, source: String?, onClick: () -> Unit) {
    Text(
        title + (source?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodySmall, color = Accent,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 5.dp),
    )
}

@Composable
private fun Note(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 6.dp))
