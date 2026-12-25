package com.abhinavxt.newsforge.ui.chart

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.ta.PriceRange
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Ink500

/**
 * Where the price sits inside a range, as a bar with a marker.
 *
 * Used for the 52-week window. A high and a low as two numbers require the reader to do
 * the subtraction; a marker two thirds along says the same thing without arithmetic, and
 * the numbers stay underneath for when the exact figure is the point.
 */
@Composable
fun RangeBar(
    label: String,
    range: PriceRange,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(Modifier.fillMaxWidth().height(20.dp).padding(vertical = 6.dp)) {
            Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                val track = size.height / 2f
                drawLine(
                    color = Ink500,
                    start = Offset(0f, track),
                    end = Offset(size.width, track),
                    strokeWidth = size.height,
                )
                val position = range.position
                if (position != null) {
                    val x = (size.width * position).toFloat()
                    drawLine(
                        color = Accent,
                        start = Offset(x, 0f),
                        end = Offset(x, size.height),
                        strokeWidth = 3f,
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                text = formatPrice(range.low),
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
            )
            Text(
                text = formatPrice(range.high),
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
            )
        }
    }
}
