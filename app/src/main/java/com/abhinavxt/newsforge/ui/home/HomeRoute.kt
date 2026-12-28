package com.abhinavxt.newsforge.ui.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.theme.Chalk500

/** The first tab. */
@Composable
fun HomeRoute(onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize()) {
        ScreenHeader(title = "Home") {
            // IconButton for its 48 dp touch target; the way to Settings must be easy to hit.
            IconButton(onClick = onOpenSettings) {
                Icon(
                    painter = painterResource(R.drawable.ic_settings),
                    contentDescription = "Settings",
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
        }
        HomePlaceholder()
    }
}

@Composable
private fun HomePlaceholder() {
    Text(
        text = "Home is being set up",
        style = MaterialTheme.typography.bodyMedium,
        color = Chalk500,
        modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter + 2.dp, vertical = 12.dp),
    )
}
