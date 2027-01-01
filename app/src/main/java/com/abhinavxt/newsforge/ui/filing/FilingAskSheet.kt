package com.abhinavxt.newsforge.ui.filing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.core.assist.FilingAsk
import com.abhinavxt.newsforge.core.filing.FilingFigures
import com.abhinavxt.newsforge.data.AssistantService
import com.abhinavxt.newsforge.ui.ask.AskSheet

/** Questions about the PDF on the screen. */
@Composable
fun FilingAskSheet(
    vm: FilingAskViewModel,
    url: String,
    title: String?,
    ready: FilingState.Ready,
    onSetUp: () -> Unit,
    onDismiss: () -> Unit,
) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.read(ready.file, ready.pages) }
    val claude = state.model.service == AssistantService.CLAUDE
    val sent = when (val plan = state.plan) {
        null -> "Reading the document…"
        is FilingAsk.Plan.Text -> when {
            plan.unread > 0 ->
                "${plan.unread} of the ${plan.read} pages could not be read, and the file is too large to send whole " +
                    "(the limit is ${FilingAsk.size(FilingAsk.MAX_FILE_BYTES)} and ${FilingAsk.MAX_FILE_PAGES} pages). " +
                    "Only the text is sent" + if (plan.cut) ", and only its first part." else "."
            plan.cut -> "This document is long: only the text of its first part is sent."
            else -> "The document's text is sent with each question."
        }
        is FilingAsk.Plan.WholeFile ->
            "Not all of this PDF can be read as text, so the whole file (${plan.pages} pages, ${FilingAsk.size(plan.bytes)}) is sent with each question."
        FilingAsk.Plan.TooLarge ->
            "The app could read little or no text in this PDF, and it is too large to send whole: the limit is " +
                "${FilingAsk.size(FilingAsk.MAX_FILE_BYTES)} and ${FilingAsk.MAX_FILE_PAGES} pages."
    }
    AskSheet(
        subject = title?.takeIf { it.isNotBlank() } ?: "This document",
        notes = listOf(
            "Answered by ${state.model.label}",
            sent,
            if (claude) "Each question is charged to your Claude key and sends this document to Anthropic."
            // Both Gemini models offered are on the free plan.
            else "On Gemini's free plan, Google may use what is sent, this document included, to improve its products.",
        ),
        noKey = "Questions about a document are answered with your own Gemini or Claude key. Add one in Ask NewsForge, then come back.",
        turns = state.turns,
        thinking = state.thinking,
        thinkingNote = "Reading the document and thinking…",
        error = state.error,
        hasKey = state.hasKey,
        canAsk = state.plan != FilingAsk.Plan.TooLarge,
        suggestions = if (FilingFigures.isResult(url, title)) FilingAsk.RESULT_SUGGESTIONS else FilingAsk.SUGGESTIONS,
        placeholder = "Ask about this document…",
        field = vm.field,
        onField = { vm.field = it },
        onSend = { vm.send(ready.file, ready.pages) },
        onAsk = { vm.ask(it, ready.file, ready.pages) },
        onNewChat = vm::newChat,
        onSetUp = onSetUp,
        onDismiss = onDismiss,
    )
}
