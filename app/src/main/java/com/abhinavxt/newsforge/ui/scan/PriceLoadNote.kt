package com.abhinavxt.newsforge.ui.scan

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.theme.Chalk500

/** How far back the daily prices go, and the way to load the rest on mobile data. */
@Composable
fun PriceLoadNote(status: PriceStatus, onLoadRest: () -> Unit) {
    Column(Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 2.dp)) {
        Text(status.line, style = MaterialTheme.typography.bodySmall, color = Chalk500)
        status.restMegabytes?.let {
            Text(
                "Load the rest (about $it MB)",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable(role = Role.Button, onClick = onLoadRest).padding(vertical = 8.dp),
            )
        }
    }
}
