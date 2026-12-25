package com.abhinavxt.newsforge.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.data.ticks
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.util.RelativeTime
import kotlinx.coroutines.delay

/**
 * Pull to refresh for a screen with its own refresh button. The spinner is the screen's only
 * loading indicator, and a pull while [isRefreshing] does nothing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NfPullToRefresh(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    // A refresh over within a frame is never seen as running, which leaves the spinner stuck.
    var pulled by remember { mutableStateOf(false) }
    if (pulled) {
        LaunchedEffect(Unit) {
            delay(MIN_SPIN_MS)
            pulled = false
        }
    }
    PullToRefreshBox(
        isRefreshing = isRefreshing || pulled,
        onRefresh = {
            if (!isRefreshing) {
                haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                pulled = true
                onRefresh()
            }
        },
        modifier = modifier.fillMaxSize(),
        content = content,
    )
}

/** Lets content that does not scroll itself, an empty state or a chart, be pulled. */
@Composable
fun PullFill(content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = maxHeight
        Box(Modifier.verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth().height(height)) { content() }
        }
    }
}

/** How old the figures on screen are; [atMillis] is when they were fetched. */
@Composable
fun UpdatedAgo(atMillis: Long, modifier: Modifier = Modifier) {
    // The clock is read here so only this line recomposes as it ages.
    val now by remember { ticks(AGE_TICK_MS, System::currentTimeMillis) }.collectAsState(System.currentTimeMillis())
    Text(
        RelativeTime.updated(atMillis, now),
        style = MaterialTheme.typography.labelSmall,
        color = Chalk500,
        modifier = modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 2.dp),
    )
}

private const val MIN_SPIN_MS = 500L
private const val AGE_TICK_MS = 30_000L
