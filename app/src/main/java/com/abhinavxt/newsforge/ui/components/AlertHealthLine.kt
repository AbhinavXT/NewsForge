package com.abhinavxt.newsforge.ui.components

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.abhinavxt.newsforge.NewsForgeApp
import com.abhinavxt.newsforge.core.notify.AlertHealth
import com.abhinavxt.newsforge.core.rank.MarketSchedule
import com.abhinavxt.newsforge.ui.util.BackgroundStart
import com.abhinavxt.newsforge.work.MarketWatchWorker

/**
 * One line, with the button that fixes it, when something is in the way of alerts. Draws
 * nothing otherwise. Re-read on resume, since most fixes happen in system settings.
 */
@Composable
fun AlertHealthLine(
    modifier: Modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
    onTurnOn: (() -> Unit)? = null,
    /** As [AlertHealth.of] has it. */
    live: Boolean = true,
    /** Which alerts this is about, where the screen has other checks too. */
    prefix: String = "",
) {
    val context = LocalContext.current
    val app = (context.applicationContext as NewsForgeApp).container
    var health by remember { mutableStateOf<AlertHealth?>(null) }
    var taps by remember { mutableIntStateOf(0) }
    val watchOn by app.watchPreferences.enabledState.collectAsStateWithLifecycle()
    val alertsOn by app.alertPreferences.enabledState.collectAsStateWithLifecycle()
    LifecycleResumeEffect(alertsOn, watchOn, taps, live) {
        health = AlertHealth.of(
            canPost = app.notifier.hasPermission(),
            alertsOn = alertsOn,
            watchOn = watchOn,
            refused = app.watchPreferences.lastRefusedAt > 0L,
            batteryExempt = BackgroundStart.isExempt(context),
            sessionActive = MarketSchedule.isSessionActive(System.currentTimeMillis()),
            live = live,
        )
        onPauseOrDispose { }
    }
    val shown = health ?: return
    NfCard(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(prefix + shown.line, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = {
                when (shown) {
                    AlertHealth.BLOCKED -> context.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                    )
                    AlertHealth.ALERTS_OFF -> app.alertPreferences.enabled = true
                    AlertHealth.WATCH_OFF -> if (onTurnOn != null) onTurnOn() else {
                        app.watchPreferences.enabled = true
                        if (!BackgroundStart.isExempt(context)) BackgroundStart.request(context)
                        MarketWatchWorker.reschedule(context)
                    }
                    AlertHealth.REFUSED_ALLOWED -> MarketWatchWorker.reschedule(context)
                    AlertHealth.REFUSED, AlertHealth.BATTERY_LIMITED -> BackgroundStart.request(context)
                }
                taps++
            }) { Text(shown.action) }
        }
    }
}
