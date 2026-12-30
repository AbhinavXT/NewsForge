package com.abhinavxt.newsforge.ui.crash

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.abhinavxt.newsforge.data.CrashLog
import com.abhinavxt.newsforge.ui.theme.Mono
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** After the app has closed by itself: what is known of it, to copy. Shown until it is closed. */
@Composable
fun CrashNotice(log: CrashLog) {
    var report by rememberSaveable { mutableStateOf<String?>(null) }
    var copied by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(log) { if (report == null) report = withContext(Dispatchers.IO) { log.unseen() } }
    val text = report ?: return
    val context = LocalContext.current
    AlertDialog(
        // Only its own button closes it, so that a stray tap does not lose the details.
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text("NewsForge closed by itself") },
        text = {
            Column {
                Text("Copy these details and send them to whoever looks after the app. Nothing is sent by itself.")
                Text(
                    text,
                    Modifier.padding(top = 12.dp).heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = Mono,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("NewsForge crash details", text))
                copied = true
            }) { Text(if (copied) "Copied" else "Copy") }
        },
        dismissButton = {
            TextButton(onClick = {
                log.markSeen()
                report = null
                copied = false
            }) { Text("Close") }
        },
    )
}
