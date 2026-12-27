package com.abhinavxt.newsforge.ui.scan

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.core.feed.DefaultFeeds
import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.NewsForgeApp
import com.abhinavxt.newsforge.core.notify.AlertHealth
import com.abhinavxt.newsforge.core.notify.NotificationPolicy
import com.abhinavxt.newsforge.core.scan.AlertTiming
import com.abhinavxt.newsforge.core.scan.ScanAlerts
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.ScanAlert
import com.abhinavxt.newsforge.data.ScanSettings
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.notify.Notifier
import com.abhinavxt.newsforge.ui.components.AlertHealthLine
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.Chalk500

/** The switch under the selected scan: ring when a stock newly enters it on one list. */
@Composable
internal fun ScanAlertSwitch(
    rule: ScanRule, settings: ScanSettings, shown: ScanUniverse, status: AlertStatus?,
    onSet: (String, ScanUniverse) -> Unit, onRemove: (String) -> Unit, onLoadRest: () -> Unit, onOpenFeeds: () -> Unit,
) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val alert = settings.alerts.firstOrNull { it.ruleId == rule.id }
    val lists = ScanUniverse.entries.filter { ScanAlerts.timing(rule, it.alertList) != null }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        val refusal = if (alert == null) settings.alertRefusal(rule.id, shown) else null
        if (refusal != null) {
            val instead = if (lists.isNotEmpty() && shown !in lists) " Choose ${lists.first().label} above to turn one on." else ""
            Text("No entry alert. $refusal$instead", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            return@Column
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = alert != null, role = Role.Switch) { on ->
                if (!on) {
                    onRemove(rule.id)
                } else {
                    onSet(rule.id, shown)
                    val app = (context.applicationContext as NewsForgeApp).container
                    if (Build.VERSION.SDK_INT >= 33 && !app.notifier.hasPermission()) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Alert me when a stock enters", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(end = 8.dp))
            Switch(checked = alert != null, onCheckedChange = null)
        }
        if (alert == null) return@Column
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (list in lists) {
                val chosen = list == alert.list
                NfChip(list.label, chosen, { onSet(rule.id, list) }, Modifier.heightIn(min = 48.dp).semantics { selected = chosen })
            }
        }
        val quietly = if (ScanAlerts.timing(rule, alert.list.alertList) != null) " Stocks already in it do not ring." else ""
        Text(ScanAlerts.timingNote(rule, alert.list.alertList) + quietly, style = MaterialTheme.typography.bodySmall, color = Chalk500)
        status?.lines?.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = Chalk500) }
        status?.restMegabytes?.let { TextButton(onClick = onLoadRest) { Text("Load the rest (about $it MB)") } }
        InTheWay(live = ScanAlerts.timing(rule, alert.list.alertList) == AlertTiming.LIVE)
        ResultsFeedOff(rule, onOpenFeeds)
    }
}

/** What would keep a scan alert from arriving, with the way out. Read again on coming back to the page. */
@Composable
private fun InTheWay(live: Boolean) {
    val context = LocalContext.current
    val app = (context.applicationContext as NewsForgeApp).container
    var blocked by remember { mutableStateOf(false) }
    var quiet by remember { mutableStateOf<String?>(null) }
    LifecycleResumeEffect(Unit) {
        // Permission and the main switch are the health line's, above; this is what it does not look at.
        blocked = AlertHealth.scanSilence(app.notifier.hasPermission(), true, app.notifier.scanAlertsBlocked()) == AlertHealth.SCAN_CHANNEL_BLOCKED
        val alerts = app.alertPreferences.settings()
        quiet = alerts.quietUntil.toString().takeIf { NotificationPolicy.isQuiet(System.currentTimeMillis(), alerts) }
        onPauseOrDispose { }
    }
    AlertHealthLine(Modifier.padding(vertical = 4.dp), live = live)
    if (blocked) {
        Text(AlertHealth.SCAN_CHANNEL_BLOCKED, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        TextButton(onClick = {
            context.startActivity(
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, Notifier.CHANNEL_SCAN_ALERTS),
            )
        }) { Text("Open settings") }
    }
    quiet?.let {
        Text(
            "Quiet hours are on until $it, so nothing is checked for alerts till then. They are under Settings, Notifications.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** Results dates come from one feed, without which an alert that asks for them goes quiet. */
@Composable
private fun ResultsFeedOff(rule: ScanRule, onOpenFeeds: () -> Unit) {
    val app = (LocalContext.current.applicationContext as NewsForgeApp).container
    val feeds by remember { app.repository.configuredFeeds() }.collectAsStateWithLifecycle(emptyList())
    val feed = feeds.firstOrNull { it.id == DefaultFeeds.NSE_FEEDS.first { f -> f.kind == FeedKind.NSE_BOARD_MEETING }.id }
    val note = feed?.let { ScanAlerts.feedOffNote(rule, it.name, it.enabled) } ?: return
    Text(
        note,
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
    )
    TextButton(onClick = onOpenFeeds) { Text("Open feeds") }
}

/** Every scan alert, to see and turn off in one place. */
@Composable
internal fun ScanAlertList(alerts: List<Pair<ScanRule, ScanAlert>>, onRemove: (String) -> Unit) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
        for ((rule, alert) in alerts) {
            FlowRow(
                Modifier.fillMaxWidth().padding(vertical = 4.dp).heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text("${rule.name} · ${alert.list.label}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 8.dp))
                TonalButton("Turn off", { onRemove(rule.id) }, Modifier.semantics { contentDescription = "Turn off the alert for ${rule.name}" })
            }
        }
    }
}
