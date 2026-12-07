package org.applebush.portfolio.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import org.applebush.portfolio.R
import org.applebush.portfolio.data.Market
import org.applebush.portfolio.data.Snapshot
import org.applebush.portfolio.data.Store
import org.applebush.portfolio.ui.Fmt
import org.applebush.portfolio.ui.MainActivity
import org.applebush.portfolio.work.RefreshWorker

private val BG = Color(0xFF10141C)
private val TEXT = Color(0xFFEBF0F5)
private val MUTED = Color(0xFF8C98AA)
private val GOOD = Color(0xFF2ECC71)
private val BAD = Color(0xFFE74C3C)
private val WARN = Color(0xFFF1C40F)

class PortfolioWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val store = Store(context)
        val snap = store.snapshot()
        val error = store.lastError
        val hide = store.hideWidgetAmounts
        val signedIn = store.config() != null
        provideContent { Content(snap, error, hide, signedIn) }
    }

    @Composable
    private fun Content(snap: Snapshot?, error: String?, hide: Boolean, signedIn: Boolean) {
        val size = LocalSize.current
        val session = Market.session()
        val stale = snap == null ||
            (session.live && System.currentTimeMillis() - snap.fetchedAt > Market.widgetMaxAgeMillis(session) * 3)

        Column(
            modifier = GlanceModifier.fillMaxSize()
                .background(BG)
                .cornerRadius(16.dp)
                .padding(12.dp)
                .clickable(actionStartActivity<MainActivity>()),
        ) {
            Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "PORTFOLIO",
                    style = TextStyle(color = ColorProvider(MUTED), fontSize = 11.sp),
                    modifier = GlanceModifier.defaultWeight(),
                )
                Image(
                    provider = ImageProvider(R.drawable.ic_refresh),
                    contentDescription = "Refresh",
                    modifier = GlanceModifier.size(20.dp).clickable(actionRunCallback<RefreshAction>()),
                )
            }

            if (!signedIn || snap == null) {
                Spacer(GlanceModifier.height(8.dp))
                Text(
                    if (!signedIn) "Open the app to connect" else (error ?: "Loading…"),
                    style = TextStyle(color = ColorProvider(MUTED), fontSize = 13.sp),
                )
                return@Column
            }

            val up = (snap.dayUsd ?: 0.0) >= 0
            val dayColor = if (up) GOOD else BAD
            val arrow = if (up) "▲" else "▼"
            val wide = size.width >= 200.dp

            Text(
                if (hide) "••••••" else if (wide) Fmt.money(snap.total) else Fmt.compact(snap.total),
                style = TextStyle(
                    color = ColorProvider(if (stale) WARN else TEXT),
                    fontSize = if (size.width >= 250.dp) 28.sp else 22.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
            Text(
                if (hide) "$arrow ${Fmt.pct(snap.dayPct)} today"
                else "$arrow ${Fmt.change(snap.dayUsd)}  ${Fmt.pct(snap.dayPct)}",
                style = TextStyle(color = ColorProvider(dayColor), fontSize = 14.sp, fontWeight = FontWeight.Bold),
                maxLines = 1,
            )

            // Movers only when there is room: ~22dp per row below the header block.
            val rows = ((size.height.value - 100f) / 22f).toInt().coerceIn(0, 6)
            if (rows > 0) {
                Spacer(GlanceModifier.height(6.dp))
                val movers = snap.movers.take(rows)
                if (movers.isEmpty()) {
                    Text("No moves yet today", style = TextStyle(color = ColorProvider(MUTED), fontSize = 12.sp))
                }
                for (m in movers) {
                    val c = if ((m.dayUsd ?: 0.0) >= 0) GOOD else BAD
                    Row(modifier = GlanceModifier.fillMaxWidth().height(22.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            m.symbol.take(8),
                            style = TextStyle(color = ColorProvider(TEXT), fontSize = 13.sp, fontWeight = FontWeight.Bold),
                            modifier = GlanceModifier.defaultWeight(),
                            maxLines = 1,
                        )
                        Text(
                            if (hide || !wide) Fmt.pct(m.dayPct) else "${Fmt.pct(m.dayPct)}  ${Fmt.change(m.dayUsd)}",
                            style = TextStyle(color = ColorProvider(c), fontSize = 13.sp),
                            maxLines = 1,
                        )
                    }
                }
            }

            Spacer(GlanceModifier.defaultWeight())
            Text(
                when {
                    error != null -> "Last poll failed · ${Fmt.time(snap.fetchedAt)}"
                    snap.pricesDelayed != null -> "Prices delayed · ${Fmt.time(snap.fetchedAt)}"
                    else -> "${session.label} · ${Fmt.time(snap.fetchedAt)}"
                },
                style = TextStyle(
                    color = ColorProvider(if (error != null || stale || snap.pricesDelayed != null) WARN else MUTED),
                    fontSize = 10.sp,
                ),
                maxLines = 1,
            )
        }
    }
}

class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        RefreshWorker.runNow(context)
    }
}

class PortfolioWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PortfolioWidget()
}
