package org.applebush.portfolio.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.applebush.portfolio.data.AlphaVantage
import org.applebush.portfolio.data.ChartPoint
import org.applebush.portfolio.data.DividendEstimate
import org.applebush.portfolio.data.Store
import org.applebush.portfolio.data.DivRange
import org.applebush.portfolio.data.DividendPayment
import org.applebush.portfolio.data.DividendSummary
import org.applebush.portfolio.data.Holding
import org.applebush.portfolio.data.Repository
import org.applebush.portfolio.data.Snapshot
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Dividend income: total for the range, a bar per month or year, the trailing-12-month run rate
 * and yield on today's value, which holdings paid, and the individual payments.
 */
@Composable
fun DividendsTab(snap: Snapshot?, refreshTick: Int, onOpen: (Holding) -> Unit) {
    val ctx = LocalContext.current
    var range by rememberSaveable { mutableStateOf(DivRange.Y1) }
    // Each range is kept once loaded, so flipping between chips is instant. The top-bar ↻ starts over.
    val cache = remember(refreshTick) { mutableStateMapOf<DivRange, DividendSummary>() }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var showAll by rememberSaveable(range) { mutableStateOf(false) }

    // Forward estimate from Alpha Vantage. Independent of the range chips.
    val store = remember { Store(ctx) }
    val hasKey = remember(refreshTick) { store.alphaVantageKey != null }
    var avCache by remember { mutableStateOf(store.avCache()) }
    var avStatus by remember { mutableStateOf<String?>(null) }
    var avNote by remember { mutableStateOf<String?>(null) }
    val haveHoldings = snap?.holdings?.isNotEmpty() == true
    LaunchedEffect(hasKey, refreshTick, haveHoldings) {
        val holdings = snap?.holdings ?: return@LaunchedEffect
        if (!hasKey || holdings.isEmpty()) return@LaunchedEffect
        avNote = null
        try {
            avNote = AlphaVantage.refresh(store, holdings) { done, of, c ->
                avCache = c
                avStatus = "Updating estimates from Alpha Vantage… $done of $of"
            }
        } finally {
            avStatus = null
        }
    }
    val est = remember(snap, avCache) { snap?.let { AlphaVantage.estimate(it.holdings, avCache) } }

    LaunchedEffect(range, refreshTick) {
        if (cache.containsKey(range)) return@LaunchedEffect
        val repo = Repository.get(ctx) ?: return@LaunchedEffect
        loading = true
        error = null
        try {
            cache[range] = repo.dividends(range)
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        } finally {
            loading = false
        }
    }

    val d = cache[range]
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(DivRange.entries.toList()) { r ->
                    FilterChip(selected = r == range, onClick = { range = r }, label = { Text(r.label) })
                }
            }
        }
        error?.let { item { ErrorCard(it) } }
        if (d == null) {
            item { Text(if (loading) "Loading…" else "", color = Muted, modifier = Modifier.padding(top = 8.dp)) }
            estimateItems(hasKey, est, null, avStatus, avNote, snap, onOpen)
            return@LazyColumn
        }

        // ---- headline
        item {
            Column(Modifier.padding(top = 8.dp, bottom = 4.dp)) {
                Text(Fmt.money(d.total, cents = d.total < 1000), fontSize = 34.sp, fontWeight = FontWeight.Bold, color = TextMain)
                Text("dividends received · ${rangeWords(d.range)}", color = Muted, fontSize = 14.sp)
            }
        }

        if (d.total <= 0.0 && d.payments.isNullOrEmpty()) {
            item {
                Text(
                    "No dividends recorded in this range. Ghostfolio only counts dividends that are entered " +
                        "or imported as Dividend activities.",
                    color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp),
                )
            }
            estimateItems(hasKey, est, null, avStatus, avNote, snap, onOpen)
            return@LazyColumn
        }

        // ---- bars
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardBg).padding(14.dp)
            ) {
                BarChart(d.buckets, byYear = d.range.byYear)
            }
        }

        // ---- income run rate
        val ttm = d.trailing12
        if (ttm != null && ttm > 0) {
            item { SectionLabel("Income run rate") }
            item {
                val total = snap?.total?.takeIf { it > 0 }
                StatCard(
                    listOfNotNull(
                        "Last 12 months" to plain(Fmt.money(ttm)),
                        "Per month (average)" to plain(Fmt.money(ttm / 12)),
                        total?.let { "Yield on today's value" to plain(String.format(Locale.US, "%.2f%%", ttm / it * 100)) },
                    )
                )
            }
            item {
                Text(
                    "Based on what was actually paid over the last 12 months, not on announced rates. " +
                        "Funds that pay once a year (December capital gains and dividends) make this jump around year-end.",
                    color = Muted, fontSize = 11.sp,
                )
            }
        }

        // ---- forward estimate
        estimateItems(hasKey, est, ttm, avStatus, avNote, snap, onOpen)

        // ---- by holding
        val payments = d.payments
        if (payments == null) {
            item {
                Text(
                    "The per-holding breakdown and payment list need Ghostfolio's activity list, which couldn't be read." +
                        (d.paymentsError?.let { "\n\n$it" } ?: ""),
                    color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp),
                )
            }
            return@LazyColumn
        }
        val sources = d.bySource
        if (sources.isNotEmpty()) {
            item { SectionLabel("By holding") }
            val listTotal = sources.sumOf { it.total }.takeIf { it > 0 } ?: 1.0
            items(sources, key = { "src-" + it.symbol }) { s ->
                val held = snap?.holdings?.firstOrNull { it.symbol == s.symbol }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardBg)
                        .clickable(enabled = held != null) { held?.let(onOpen) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(s.symbol, fontWeight = FontWeight.Bold, color = TextMain, maxLines = 1)
                        Text(
                            listOfNotNull(
                                s.name,
                                "${s.payments} payment${if (s.payments == 1) "" else "s"}",
                                if (held == null) "sold" else null,
                            ).joinToString(" · "),
                            color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        Text(Fmt.money(s.total, cents = true), fontWeight = FontWeight.Bold, color = TextMain)
                        Text(String.format(Locale.US, "%.1f%% of total", s.total / listTotal * 100), color = Muted, fontSize = 12.sp)
                    }
                }
            }
        }

        // ---- payments
        if (payments.isNotEmpty()) {
            item { SectionLabel("Payments") }
            val shown = if (showAll) payments else payments.take(12)
            items(shown) { p -> PaymentRow(p) }
            if (payments.size > shown.size) {
                item {
                    TextButton(onClick = { showAll = true }) { Text("Show all ${payments.size} payments") }
                }
            }
        }
    }
}

@Composable
private fun PaymentRow(p: DividendPayment) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardBg)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(payDay(p.epochDay), color = Muted, fontSize = 13.sp, modifier = Modifier.width(84.dp))
        Column(Modifier.weight(1f)) {
            Text(p.symbol, fontWeight = FontWeight.SemiBold, color = TextMain, maxLines = 1)
            p.account?.let { Text(it, color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Text(Fmt.money(p.amount, cents = true), color = Good, fontWeight = FontWeight.SemiBold)
    }
}

// ---------------------------------------------------------------- forward estimate

private fun LazyListScope.estimateItems(
    hasKey: Boolean,
    est: DividendEstimate?,
    received12: Double?,
    status: String?,
    note: String?,
    snap: Snapshot?,
    onOpen: (Holding) -> Unit,
) {
    item { SectionLabel("Next 12 months (estimate)") }
    if (!hasKey) {
        item {
            Text(
                "Add an Alpha Vantage API key in Settings to estimate the next 12 months of dividends " +
                    "from what you hold today.",
                color = Muted, fontSize = 12.sp,
            )
        }
        return
    }
    status?.let { item { Text(it, color = Muted, fontSize = 12.sp) } }
    note?.let { item { Text(it, color = Muted, fontSize = 12.sp) } }
    if (est == null || (est.holdings.isEmpty() && est.noDividends.isEmpty())) {
        if (status == null && note == null) {
            item { Text("Waiting for the first lookup.", color = Muted, fontSize = 12.sp) }
        }
        return
    }

    item {
        val total = snap?.total?.takeIf { it > 0 }
        val vs = received12?.takeIf { it > 0 && est.waiting.isEmpty() }?.let { est.annual - it }
        StatCard(
            listOfNotNull(
                "Expected income" to plain(Fmt.money(est.annual)),
                "Per month (average)" to plain(Fmt.money(est.annual / 12)),
                total?.let { "Yield on today's value" to plain(String.format(Locale.US, "%.2f%%", est.annual / it * 100)) },
                vs?.let { "Compared with last 12 months" to colored(Fmt.change(it), it) },
            )
        )
    }
    if (est.months.any { it.value > 0 }) {
        item {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardBg).padding(14.dp)) {
                BarChart(est.months, byYear = false, future = true)
            }
        }
    }

    if (est.upcoming.isNotEmpty()) {
        item { SectionLabel("Declared, not yet paid") }
        items(est.upcoming) { u ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardBg)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(payDay(u.payEpochDay ?: u.exEpochDay), color = Muted, fontSize = 13.sp, modifier = Modifier.width(84.dp))
                Column(Modifier.weight(1f)) {
                    Text(u.symbol, fontWeight = FontWeight.SemiBold, color = TextMain, maxLines = 1)
                    Text(
                        "ex-date ${payDay(u.exEpochDay)} · $" +
                            String.format(Locale.US, "%.4f", u.perShare).trimEnd('0').trimEnd('.') + "/share",
                        color = Muted, fontSize = 11.sp, maxLines = 1,
                    )
                }
                Text(Fmt.money(u.amount, cents = true), color = Good, fontWeight = FontWeight.SemiBold)
            }
        }
    }

    if (est.holdings.isNotEmpty()) {
        item { SectionLabel("Expected by holding") }
        items(est.holdings, key = { "est-" + it.symbol }) { h ->
            val held = snap?.holdings?.firstOrNull { it.symbol == h.symbol }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardBg)
                    .clickable(enabled = held != null) { held?.let(onOpen) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(h.symbol, fontWeight = FontWeight.Bold, color = TextMain, maxLines = 1)
                    Text(
                        listOfNotNull(
                            AlphaVantage.frequencyWords(h.paymentsPerYear),
                            h.growthPct?.let { (if (it >= 0) "+" else "−") + String.format(Locale.US, "%.1f%%/yr over 5 yrs", kotlin.math.abs(it)) },
                        ).joinToString(" · "),
                        color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(Fmt.money(h.annual, cents = h.annual < 1000), fontWeight = FontWeight.Bold, color = TextMain)
                    h.yieldPct?.let { Text(String.format(Locale.US, "%.2f%% yield", it), color = Muted, fontSize = 12.sp) }
                }
            }
        }
    }

    item {
        val lines = buildList {
            add(
                "Assumes each holding keeps paying per share what it paid over its last year of payments, " +
                    "on the shares you hold today. Growth is the yearly change in per-share dividends over the last five full years."
            )
            if (est.waiting.isNotEmpty()) {
                add("Not looked up yet (${est.waiting.size}): ${est.waiting.joinToString(", ")}. The free key allows 25 lookups a day, so these load over the next day or two.")
            }
            if (est.noDividends.isNotEmpty()) {
                add("No dividends in the last year, or not known to Alpha Vantage: ${est.noDividends.joinToString(", ")}.")
            }
        }
        Text(lines.joinToString("\n\n"), color = Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

// ---------------------------------------------------------------- bar chart

/** One bar per bucket. Tap a bar to read its amount; the latest bucket is selected to start. */
@Composable
private fun BarChart(points: List<ChartPoint>, byYear: Boolean, future: Boolean = false) {
    if (points.isEmpty()) return
    var selected by remember(points) { mutableStateOf(if (future) 0 else points.lastIndex) }
    val sel = points.getOrNull(selected) ?: points.last()
    val max = points.maxOf { it.value }.takeIf { it > 0 } ?: 1.0

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        Text(if (future) LocalDate.ofEpochDay(sel.epochDay).format(MONTH_YEAR) else bucketName(sel.epochDay, byYear), color = Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(Fmt.money(sel.value, cents = sel.value < 1000), color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
    Spacer(Modifier.height(10.dp))
    Canvas(
        Modifier.fillMaxWidth().height(150.dp).pointerInput(points) {
            detectTapGestures { o ->
                val slot = size.width.toFloat() / points.size
                selected = (o.x / slot).toInt().coerceIn(0, points.lastIndex)
            }
        }
    ) {
        val slot = size.width / points.size
        val barW = slot * 0.62f
        val r = CornerRadius(3.dp.toPx(), 3.dp.toPx())
        points.forEachIndexed { i, p ->
            val h = (p.value / max).toFloat() * size.height
            val x = i * slot + (slot - barW) / 2
            if (p.value > 0) {
                drawRoundRect(
                    color = if (i == selected) Good else Good.copy(alpha = 0.45f),
                    topLeft = Offset(x, size.height - h),
                    size = Size(barW, h),
                    cornerRadius = r,
                )
            } else if (i == selected) {
                drawRect(Muted, topLeft = Offset(x, size.height - 2.dp.toPx()), size = Size(barW, 2.dp.toPx()))
            }
        }
        drawRect(Muted.copy(alpha = 0.4f), topLeft = Offset(0f, size.height - 1f), size = Size(size.width, 1f))
    }
    Spacer(Modifier.height(4.dp))
    // Axis: one label per bar when there's room, otherwise first and last only.
    if (points.size <= 13) {
        Row(Modifier.fillMaxWidth()) {
            points.forEachIndexed { i, p ->
                Text(
                    axisLabel(p.epochDay, byYear, points.size),
                    color = if (i == selected) TextMain else Muted, fontSize = 10.sp,
                    textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.weight(1f),
                )
            }
        }
    } else {
        Row(Modifier.fillMaxWidth()) {
            Text(axisLabel(points.first().epochDay, byYear, 0), color = Muted, fontSize = 10.sp)
            Spacer(Modifier.weight(1f))
            Text(axisLabel(points.last().epochDay, byYear, 0), color = Muted, fontSize = 10.sp)
        }
    }
}

// ---------------------------------------------------------------- formatting

private val MONTH_YEAR = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)
private val SHORT_DAY = DateTimeFormatter.ofPattern("MMM d", Locale.US)
private val FULL_DAY = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

private fun bucketName(epochDay: Long, byYear: Boolean): String {
    val d = LocalDate.ofEpochDay(epochDay)
    val now = LocalDate.now()
    return when {
        byYear && d.year == now.year -> "${d.year} so far"
        byYear -> d.year.toString()
        d.year == now.year && d.month == now.month -> d.format(MONTH_YEAR) + " so far"
        else -> d.format(MONTH_YEAR)
    }
}

private fun axisLabel(epochDay: Long, byYear: Boolean, count: Int): String {
    val d = LocalDate.ofEpochDay(epochDay)
    return when {
        byYear && count > 7 -> "'" + (d.year % 100).toString().padStart(2, '0')
        byYear -> d.year.toString()
        else -> d.month.getDisplayName(java.time.format.TextStyle.NARROW, Locale.US)
    }
}

private fun payDay(epochDay: Long): String {
    val d = LocalDate.ofEpochDay(epochDay)
    return d.format(if (d.year == LocalDate.now().year) SHORT_DAY else FULL_DAY)
}

private fun rangeWords(r: DivRange): String = when (r) {
    DivRange.YTD -> "this year"
    DivRange.Y1 -> "last 12 months"
    DivRange.Y5 -> "last 5 years"
    DivRange.MAX -> "all time"
}

// ---------------------------------------------------------------- tab icon

/** Material "attach_money" ($). Not in material-icons-core, so it's drawn from its path here. */
val DividendIcon: ImageVector by lazy {
    ImageVector.Builder("Dividends", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = addPathNodes(
            "M11.8,10.9c-2.27,-0.59 -3,-1.2 -3,-2.15 0,-1.09 1.01,-1.85 2.7,-1.85 1.78,0 2.44,0.85 2.5,2.1h2.21" +
                "c-0.07,-1.72 -1.12,-3.3 -3.21,-3.81V3h-3v2.16c-1.94,0.42 -3.5,1.68 -3.5,3.61 0,2.31 1.91,3.46 4.7,4.13" +
                " 2.5,0.6 3,1.48 3,2.41 0,0.69 -0.49,1.79 -2.7,1.79 -2.06,0 -2.87,-0.92 -2.98,-2.1h-2.2" +
                "c0.12,2.19 1.76,3.42 3.68,3.83V21h3v-2.15c1.95,-0.37 3.5,-1.5 3.5,-3.55 0,-2.84 -2.43,-3.81 -4.7,-4.4z"
        ),
        fill = SolidColor(androidx.compose.ui.graphics.Color.Black),
    ).build()
}
