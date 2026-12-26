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

/** How far back the daily prices go, and the ways to load the rest on mobile data and to end a wait. */
@Composable
fun PriceLoadNote(status: PriceStatus, onLoadRest: () -> Unit, onLoadNow: () -> Unit) {
    Column(Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 2.dp)) {
        Text(status.line, style = MaterialTheme.typography.bodySmall, color = Chalk500)
        status.restMegabytes?.let {
            if (status.restAsked) Text("The rest (about $it MB) is loaded then.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
            else Action("Load the rest (about $it MB)", onLoadRest)
        }
        if (status.canTryNow) Action("Try now", onLoadNow)
    }
}

@Composable
private fun Action(label: String, onClick: () -> Unit) = Text(
    label,
    style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
)
