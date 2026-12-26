package com.abhinavxt.newsforge.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The "Undo" offer after a delete; a newer delete replaces the one showing. */
class Undo(private val scope: CoroutineScope) {
    val host = SnackbarHostState()
    private var job: Job? = null

    /** [stays] keeps the offer until it is taken or closed, for one that cannot be made again. */
    fun offer(message: String, stays: Boolean = false, undo: () -> Unit) {
        job?.cancel()
        job = scope.launch {
            // With an action the default is to stay until dismissed.
            val duration = if (stays) SnackbarDuration.Indefinite else SnackbarDuration.Long
            val result = host.showSnackbar(message, actionLabel = "Undo", withDismissAction = stays, duration = duration)
            if (result == SnackbarResult.ActionPerformed) undo()
        }
    }

    fun dismiss() {
        job?.cancel()
    }
}

@Composable
fun rememberUndo(): Undo {
    val scope = rememberCoroutineScope()
    return remember(scope) { Undo(scope) }
}

@Composable
fun UndoHost(undo: Undo) = SnackbarHost(undo.host) {
    // The theme leaves the inverse colours a snackbar uses at Material's purple defaults.
    Snackbar(
        it,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        actionColor = MaterialTheme.colorScheme.primary,
        dismissActionContentColor = MaterialTheme.colorScheme.onSurface,
    )
}
