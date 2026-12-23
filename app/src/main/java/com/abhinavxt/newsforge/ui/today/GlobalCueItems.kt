package com.abhinavxt.newsforge.ui.today

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.market.CueGroup
import com.abhinavxt.newsforge.core.market.GlobalCue
import com.abhinavxt.newsforge.core.market.GlobalCues
import com.abhinavxt.newsforge.ui.components.Delta
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import java.util.Locale

/** The world overnight: US futures, Asia, crude, gold, the dollar and the rupee. */
fun LazyListScope.globalCueItems(cues: List<GlobalCue>) {
    if (cues.isEmpty()) return
    item(key = "global") {
        NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
            Eyebrow("World overnight")
            GlobalCues.read(cues)?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp, bottom = 6.dp))
            }
            for (group in CueGroup.entries) {
                val rows = cues.filter { it.group == group }
                if (rows.isEmpty()) continue
                Eyebrow(group.label, Modifier.padding(top = 6.dp))
                rows.forEach { CueRow(it) }
            }
        }
    }
}

@Composable
private fun CueRow(cue: GlobalCue) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(cue.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(
            if (cue.isYield) "%.2f%%".format(Locale.US, cue.last) else "%,.2f".format(Locale.US, cue.last),
            style = NumStyle,
            color = Chalk500,
            modifier = Modifier.padding(end = 10.dp),
        )
        when {
            cue.isYield -> cue.change?.let { Delta(it * 100, suffix = " bp", decimals = 0) }
            else -> cue.changePercent?.let { Delta(it) }
        }
    }
}
