package com.abhinavxt.newsforge.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.core.home.HomeLayout
import com.abhinavxt.newsforge.core.home.HomePin
import com.abhinavxt.newsforge.core.home.HomePins
import com.abhinavxt.newsforge.core.home.PinScreen
import com.abhinavxt.newsforge.core.lists.NamedList
import com.abhinavxt.newsforge.data.HomePinQuote
import com.abhinavxt.newsforge.data.ScanSettings
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.formatMove
import com.abhinavxt.newsforge.ui.components.moveColor
import com.abhinavxt.newsforge.ui.nav.Detail
import com.abhinavxt.newsforge.ui.nav.Tab
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Hairline
import com.abhinavxt.newsforge.ui.theme.NumStyle

/** Where a shortcut leads. */
sealed interface PinTarget {
    data class Open(val detail: Detail) : PinTarget
    data class Switch(val tab: Tab) : PinTarget
}

/** Null for a pin this build cannot read. */
fun HomePin.target(): PinTarget? = when (this) {
    is HomePin.Screen -> screen.target()
    is HomePin.Scan -> PinTarget.Open(Detail.Scans(ruleId))
    is HomePin.NamedList -> PinTarget.Open(Detail.Lists(listId))
    is HomePin.Stock -> PinTarget.Open(Detail.Symbol(symbol))
    is HomePin.Unknown -> null
}

private fun PinScreen.target(): PinTarget = when (this) {
    PinScreen.SCANS -> PinTarget.Open(Detail.Scans())
    PinScreen.BOARD -> PinTarget.Open(Detail.Board)
    PinScreen.IPOS -> PinTarget.Open(Detail.Ipos)
    PinScreen.PAPER -> PinTarget.Open(Detail.Paper())
    PinScreen.ASK -> PinTarget.Open(Detail.Ask)
    PinScreen.TODAY -> PinTarget.Open(Detail.Today)
    PinScreen.RESEARCH -> PinTarget.Open(Detail.Research)
    PinScreen.LISTS -> PinTarget.Open(Detail.Lists())
    PinScreen.TOOLS -> PinTarget.Open(Detail.Tools)
    PinScreen.HEATMAP -> PinTarget.Open(Detail.Heatmap)
    PinScreen.OPTIONS -> PinTarget.Open(Detail.Options())
    PinScreen.EARNINGS -> PinTarget.Open(Detail.Earnings)
    PinScreen.FLOWS -> PinTarget.Open(Detail.Flows)
    PinScreen.PORTFOLIO_XRAY -> PinTarget.Open(Detail.Portfolio)
    PinScreen.JOURNAL -> PinTarget.Open(Detail.Journal)
    PinScreen.MORNING_BRIEF -> PinTarget.Open(Detail.MorningBrief)
    PinScreen.SWINGS -> PinTarget.Open(Detail.Swings)
    PinScreen.VALUE -> PinTarget.Open(Detail.Value)
    PinScreen.CALENDAR -> PinTarget.Switch(Tab.CALENDAR)
}

/** What is needed to name the pinned scans and lists. */
class PinNames(val scans: ScanSettings, val lists: List<NamedList>) {
    /** Null when the scan or list a pin points at is gone. */
    fun of(pin: HomePin): String? = HomePins.name(pin, { scans.rule(it)?.name }, { id -> lists.firstOrNull { it.id == id }?.name })
}

internal fun goneLabel(pin: HomePin): String =
    if (pin is HomePin.Scan) "Scan no longer saved" else "List deleted"

/** What a screen reader says for a shortcut. */
internal fun spokenPin(pin: HomePin, name: String?, quote: HomePinQuote?): String = when {
    name == null -> goneLabel(pin)
    pin is HomePin.Scan -> "Saved scan $name"
    pin is HomePin.NamedList -> "List $name"
    pin is HomePin.Stock -> listOfNotNull(
        "Stock $name",
        quote?.last?.let { "${price(it)} rupees" } ?: "price not available",
        quote?.changePercent?.let { spokenMove(it) },
    ).joinToString(", ")
    else -> "$name screen"
}

/** The reader's shortcuts, wrapping onto as many rows as they need; nothing when there are none. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PinnedSection(model: HomeViewModel, layout: HomeLayout, names: PinNames, onOpen: (PinTarget) -> Unit) {
    val pins = HomePins.shown(layout.pins)
    if (pins.isEmpty()) return
    // Prices are asked for only when a stock is pinned.
    val quotes = if (pins.any { it is HomePin.Stock }) model.pinned.collectAsStateWithLifecycle().value else emptyMap()
    var gone by rememberSaveable { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth()) {
        HomeHeading("Pinned")
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = ScreenGutter),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            pins.forEachIndexed { at, pin ->
                val name = names.of(pin)
                PinChip(
                    pin, name, (pin as? HomePin.Stock)?.let { quotes[it.symbol] },
                    first = at == 0, last = at == pins.lastIndex,
                    onOpen = { if (name == null) gone = pin.key else pin.target()?.let(onOpen) },
                    onMove = { up -> model.update { it.copy(pins = HomePins.move(it.pins, pin.key, up)) } },
                    onRemove = { model.update { it.copy(pins = HomePins.unpin(it.pins, pin.key)) } },
                )
            }
        }
    }
    val missing = pins.firstOrNull { it.key == gone && names.of(it) == null } ?: return
    AlertDialog(
        onDismissRequest = { gone = null },
        title = { Text(goneLabel(missing)) },
        text = { Text("Remove this shortcut from Home?") },
        confirmButton = {
            TextButton(onClick = { gone = null; model.update { it.copy(pins = HomePins.unpin(it.pins, missing.key)) } }) { Text("Remove") }
        },
        dismissButton = { TextButton(onClick = { gone = null }) { Text("Keep") } },
    )
}

/** A tap opens; a long press offers to move or remove. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PinChip(
    pin: HomePin,
    name: String?,
    quote: HomePinQuote?,
    first: Boolean,
    last: Boolean,
    onOpen: () -> Unit,
    onMove: (up: Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    var menu by rememberSaveable(pin.key) { mutableStateOf(false) }
    val spoken = spokenPin(pin, name, quote)
    Box {
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, Hairline)) {
            Box(
                Modifier
                    .combinedClickable(
                        role = Role.Button,
                        onClickLabel = "Open",
                        onLongClickLabel = "Shortcut options",
                        onLongClick = { menu = true },
                        onClick = onOpen,
                    )
                    .semantics { contentDescription = spoken }
                    .heightIn(min = 48.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp).clearAndSetSemantics { }) {
                    Text(
                        name ?: goneLabel(pin),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (name == null) Chalk500 else MaterialTheme.colorScheme.onSurface,
                    )
                    if (pin is HomePin.Stock) {
                        val percent = quote?.changePercent
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(quote?.last?.let { price(it) } ?: "—", style = NumStyle)
                            percent?.let { Text(formatMove(it), style = NumStyle, color = moveColor(it)) }
                        }
                    }
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (!first) DropdownMenuItem(text = { Text("Move earlier") }, onClick = { menu = false; onMove(true) })
            if (!last) DropdownMenuItem(text = { Text("Move later") }, onClick = { menu = false; onMove(false) })
            DropdownMenuItem(text = { Text("Remove from Home") }, onClick = { menu = false; onRemove() })
        }
    }
}
