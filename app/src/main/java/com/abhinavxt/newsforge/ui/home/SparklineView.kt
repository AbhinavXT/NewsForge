package com.abhinavxt.newsforge.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.home.SparkDirection
import com.abhinavxt.newsforge.core.home.Sparkline
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp

/**
 * The last few closes, faint, then today's move in full with a dot at the previous close.
 * It says nothing to a screen reader: the row speaks [Sparkline.description].
 */
@Composable
fun SparklineView(line: Sparkline, modifier: Modifier = Modifier) {
    val color = when (line.direction) {
        SparkDirection.UP -> QuoteUp
        SparkDirection.DOWN -> QuoteDown
        SparkDirection.FLAT -> Chalk500
    }
    Canvas(modifier) {
        val inset = 3.dp.toPx()
        val low = line.points.min()
        val span = line.points.max() - low
        fun at(i: Int): Offset {
            val x = inset + (size.width - 2 * inset) * i / line.points.lastIndex
            // A flat line runs through the middle.
            val y = if (span <= 0) size.height / 2 else inset + (size.height - 2 * inset) * (1 - ((line.points[i] - low) / span).toFloat())
            return Offset(x, y)
        }
        fun path(from: Int, to: Int) = Path().apply {
            moveTo(at(from).x, at(from).y)
            for (i in from + 1..to) lineTo(at(i).x, at(i).y)
        }
        val stroke = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val dot = line.previousCloseIndex
        if (dot > 0) drawPath(path(0, dot), color.copy(alpha = 0.45f), style = stroke)
        if (dot < line.points.lastIndex) drawPath(path(dot, line.points.lastIndex), color, style = stroke)
        drawCircle(color, 2.6.dp.toPx(), at(dot))
    }
}
