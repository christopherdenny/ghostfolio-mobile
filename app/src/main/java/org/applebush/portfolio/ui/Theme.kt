package org.applebush.portfolio.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.applebush.portfolio.data.ChartPoint
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

// Same palette as the Turing desk screen and the AWTRIX, so every view of the portfolio looks alike.
val Bg = Color(0xFF10141C)
val CardBg = Color(0xFF1C2330)
val TextMain = Color(0xFFEBF0F5)
val Muted = Color(0xFF8C98AA)
val Good = Color(0xFF2ECC71)
val Bad = Color(0xFFE74C3C)
val Warn = Color(0xFFF1C40F)

fun gainColor(v: Double?): Color = if ((v ?: 0.0) >= 0) Good else Bad

@Composable
fun PortfolioTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Good,
            onPrimary = Bg,
            background = Bg,
            onBackground = TextMain,
            surface = Bg,
            onSurface = TextMain,
            surfaceVariant = CardBg,
            onSurfaceVariant = Muted,
            secondaryContainer = CardBg,
            onSecondaryContainer = TextMain,
            surfaceContainer = CardBg,
            error = Bad,
        ),
        content = content,
    )
}

/** Simple line chart: green if the range ended higher than it started, red if lower. */
@Composable
fun LineChart(points: List<ChartPoint>, modifier: Modifier = Modifier) {
    if (points.size < 2) {
        Text("Not enough data for a chart in this range", color = Muted, fontSize = 13.sp, modifier = modifier)
        return
    }
    val color = if (points.last().value >= points.first().value) Good else Bad
    val min = points.minOf { it.value }
    val max = points.maxOf { it.value }
    val span = (max - min).takeIf { it > 0 } ?: 1.0
    val x0 = points.first().epochDay
    val xSpan = (points.last().epochDay - x0).coerceAtLeast(1L).toFloat()

    Column(modifier) {
        Canvas(modifier = Modifier.fillMaxWidth().height(200.dp)) {
            fun pos(p: ChartPoint) = Offset(
                x = (p.epochDay - x0) / xSpan * size.width,
                y = size.height - ((p.value - min) / span).toFloat() * size.height * 0.92f - size.height * 0.04f,
            )
            val line = Path()
            points.forEachIndexed { i, p ->
                val o = pos(p)
                if (i == 0) line.moveTo(o.x, o.y) else line.lineTo(o.x, o.y)
            }
            val fill = Path().apply {
                addPath(line)
                lineTo(size.width, size.height)
                lineTo(0f, size.height)
                close()
            }
            drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = 0.30f), Color.Transparent)))
            drawPath(line, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        Row(Modifier.fillMaxWidth()) {
            Text(day(points.first().epochDay), color = Muted, fontSize = 11.sp)
            Spacer(Modifier.weight(1f))
            Text(day(points.last().epochDay), color = Muted, fontSize = 11.sp)
        }
    }
}

private val DAY_FMT = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)
private fun day(epochDay: Long): String = LocalDate.ofEpochDay(epochDay).format(DAY_FMT)
