package org.applebush.portfolio.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.applebush.portfolio.data.Holding
import org.applebush.portfolio.data.Snapshot
import org.applebush.portfolio.data.Store
import org.applebush.portfolio.data.Valuation
import org.applebush.portfolio.data.Verdict
import org.applebush.portfolio.data.Yahoo
import java.util.Locale

/**
 * Holdings the Lynch PEG rule marks Buy (under 1.0) or Sell (over 2.0). Fairly valued ones are left
 * out. Inputs come from Yahoo once a day; the top-bar ↻ re-checks anything over an hour old.
 */
@Composable
fun BuySellTab(snap: Snapshot?, refreshTick: Int, onOpen: (Holding) -> Unit) {
    val ctx = LocalContext.current
    val store = remember { Store(ctx) }
    var cache by remember { mutableStateOf(store.valuationCache()) }
    var status by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var firstRun by remember { mutableStateOf(true) }
    val haveHoldings = snap?.holdings?.isNotEmpty() == true

    LaunchedEffect(refreshTick, haveHoldings) {
        val holdings = snap?.holdings ?: return@LaunchedEffect
        if (holdings.isEmpty()) return@LaunchedEffect
        val maxAge = if (firstRun) Yahoo.MAX_AGE_MS else 3600_000L
        firstRun = false
        note = null
        try {
            note = Yahoo.refresh(store, holdings, maxAge) { done, of, c ->
                cache = c
                status = "Checking Yahoo… $done of $of"
            }
        } finally {
            status = null
        }
    }

    // One entry per symbol held, with its valuation if there is one.
    val held = snap?.holdings.orEmpty().filter(Yahoo::eligible).groupBy { it.symbol }
    val rated = held.mapNotNull { (sym, hs) -> cache.entries[sym]?.let { Triple(hs.first(), hs.sumOf { it.value }, it) } }
    val buys = rated.filter { it.third.verdict == Verdict.BUY }.sortedBy { it.third.lynchPeg }
    val sells = rated.filter { it.third.verdict == Verdict.SELL }.sortedByDescending { it.third.lynchPeg }
    val neutral = rated.count { it.third.verdict == Verdict.NEUTRAL }
    val unrated = rated.count { it.third.verdict == Verdict.UNRATED }
    val waiting = held.keys.count { it !in cache.entries }
    val funds = snap?.holdings.orEmpty().count { it.isDiversified || it.assetSubClass.equals("ETF", ignoreCase = true) }
    val oldest = rated.minOfOrNull { it.third.fetchedAt }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Text(
                "Lynch PEG = forward P/E ÷ (earnings growth % + dividend yield %). Under 1.0 is marked Buy, " +
                    "over 2.0 Sell. Holdings in between are left out.",
                color = Muted, fontSize = 12.sp,
            )
        }
        status?.let { item { Text(it, color = Muted, fontSize = 12.sp) } }
        note?.let { item { Text(it, color = Warn, fontSize = 12.sp) } }
        if (snap == null) {
            item { Text("Loading…", color = Muted) }
            return@LazyColumn
        }

        item { SectionLabel("Buy · PEG under 1.0") }
        if (buys.isEmpty()) item { Text(if (status != null) "…" else "None right now", color = Muted, fontSize = 13.sp) }
        items(buys, key = { "buy-" + it.first.symbol }) { (h, value, v) -> SignalRow(h, value, v, Good) { onOpen(h) } }

        item { SectionLabel("Sell · PEG over 2.0") }
        if (sells.isEmpty()) item { Text(if (status != null) "…" else "None right now", color = Muted, fontSize = 13.sp) }
        items(sells, key = { "sell-" + it.first.symbol }) { (h, value, v) -> SignalRow(h, value, v, Bad) { onOpen(h) } }

        item {
            val parts = buildList {
                if (neutral > 0) add("$neutral fairly valued (1.0–2.0), not shown")
                if (unrated > 0) add("$unrated with no forward P/E or growth estimate on Yahoo")
                if (waiting > 0) add("$waiting not checked yet")
                if (funds > 0) add("$funds funds and ETFs aren't rated (no earnings forecast)")
            }
            Text(
                (parts.joinToString(" · ").takeIf { it.isNotEmpty() }?.let { "$it.\n\n" } ?: "") +
                    "Data from Yahoo Finance" + (oldest?.let { ", checked ${Fmt.time(it)}" } ?: "") +
                    ". Same rule and thresholds as the Ghostfolio Home Assistant integration. Only ticker symbols " +
                    "are sent to Yahoo. Growth is Yahoo's analyst estimate, so this is a prompt for a closer look, " +
                    "not a trade signal on its own.",
                color = Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 10.dp),
            )
        }
    }
}

@Composable
private fun SignalRow(h: Holding, value: Double, v: Valuation, accent: Color, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardBg)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(h.symbol, fontWeight = FontWeight.Bold, color = TextMain, maxLines = 1)
            h.name?.let { Text(it, color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Text(
                listOfNotNull(
                    v.forwardPe?.let { String.format(Locale.US, "fwd P/E %.1f", it) },
                    v.growth?.let { String.format(Locale.US, "growth %.0f%%", it * 100) + periodWords(v.growthPeriod) },
                    v.dividendYield?.let { String.format(Locale.US, "yield %.1f%%", it * 100) },
                ).joinToString(" · "),
                color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            analystLine(v)?.let { Text(it, color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(String.format(Locale.US, "PEG %.2f", v.lynchPeg ?: 0.0), color = accent, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Text(Fmt.money(value), color = Muted, fontSize = 12.sp)
        }
    }
}

private fun periodWords(p: String?): String = when (p) {
    "0y" -> " this yr"
    "+1y", "1y" -> " next yr"
    "+5y" -> " 5-yr"
    else -> ""
}

/** "Analysts: buy · target $210 (+12%)" when Yahoo has them. */
private fun analystLine(v: Valuation): String? {
    val rec = v.analysts?.replace('_', ' ')
    val target = v.targetPrice?.let { t ->
        val up = v.price?.takeIf { it > 0 }?.let { p -> String.format(Locale.US, " (%+.0f%%)", (t / p - 1) * 100) } ?: ""
        "target ${Fmt.money(t)}$up"
    }
    if (rec == null && target == null) return null
    return "Analysts: " + listOfNotNull(rec, target).joinToString(" · ")
}

// ---------------------------------------------------------------- holding detail section

private val CHECKED = java.text.SimpleDateFormat("MMM d, h:mm a", Locale.US)

/**
 * The Buy/Sell analysis for one holding, shown on its detail page: verdict, where it sits on the PEG
 * scale, every input, Yahoo's analyst view, and the prices at which the verdict would change.
 */
internal fun LazyListScope.valuationItems(h: Holding, v: Valuation?, error: String?) {
    val fundLike = h.isDiversified || h.assetSubClass.equals("ETF", ignoreCase = true)
    if (!fundLike && !Yahoo.eligible(h)) return   // cash, crypto, metals: nothing to say
    item { SectionLabel("Buy/Sell analysis") }
    if (fundLike) {
        item {
            Text(
                "Funds and ETFs aren't rated: the Lynch PEG rule needs one company's earnings forecast.",
                color = Muted, fontSize = 12.sp,
            )
        }
        return
    }
    if (v == null) {
        item {
            Text(
                error?.let { "Yahoo didn't answer ($it). It changes its API now and then; try again later." }
                    ?: "Checking Yahoo…",
                color = if (error != null) Warn else Muted, fontSize = 12.sp,
            )
        }
        return
    }

    item { VerdictCard(v) }

    item {
        StatCard(
            listOfNotNull(
                "Lynch PEG" to plain(v.lynchPeg?.let { String.format(Locale.US, "%.2f", it) }),
                "Forward P/E" to plain(v.forwardPe?.let { String.format(Locale.US, "%.1f", it) }),
                ("Earnings growth" + periodWords(v.growthPeriod).trim().takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty())
                    to plain(v.growth?.let { String.format(Locale.US, "%.1f%%", it * 100) }),
                "Dividend yield" to plain(String.format(Locale.US, "%.2f%%", (v.dividendYield ?: 0.0) * 100)),
                v.standardPeg?.let { "Yahoo's PEG (5-yr growth)" to plain(String.format(Locale.US, "%.2f", it)) },
                v.analysts?.let { "Analyst consensus" to plain(it.replace('_', ' ').replaceFirstChar(Char::uppercase)) },
                v.targetPrice?.let { t ->
                    val up = v.price?.takeIf { it > 0 }?.let { p -> (t / p - 1) * 100 }
                    "Analyst target" to colored(
                        Fmt.money(t, cents = true) + (up?.let { String.format(Locale.US, " (%+.0f%%)", it) } ?: ""),
                        up,
                    )
                },
                v.price?.let { "Price used" to plain(Fmt.money(it, cents = true)) },
            )
        )
    }

    // What would flip it, at today's estimates.
    val buyBelow = v.priceAtPeg(Valuation.BUY_BELOW)
    val sellAbove = v.priceAtPeg(Valuation.SELL_ABOVE)
    if (buyBelow != null && sellAbove != null && v.price != null) {
        item {
            Text(
                "At today's earnings and growth estimates this would be a Buy below ${Fmt.money(buyBelow, cents = true)} " +
                    "and a Sell above ${Fmt.money(sellAbove, cents = true)}. It's at ${Fmt.money(v.price, cents = true)}.",
                color = TextMain, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp),
            )
        }
    }

    item {
        val caveat = when {
            (v.forwardPe ?: 0.0) < 0 ->
                "Forward P/E is negative because Yahoo expects a loss. The rule still scores that under 1.0, " +
                    "but a loss-maker isn't cheap on earnings: treat this one as not rated.\n\n"
            v.growthPeriod == "0y" ->
                "Growth is Yahoo's estimate for this year, as the Home Assistant integration uses; " +
                    "a one-year estimate can swing the PEG a lot.\n\n"
            else -> ""
        }
        Text(
            caveat + "Lynch PEG = forward P/E ÷ (growth % + yield %). Under 1.0 is Buy, over 2.0 Sell, the same as " +
                "the Buy/Sell tab. From Yahoo Finance, checked ${CHECKED.format(java.util.Date(v.fetchedAt))}. " +
                "A prompt for a closer look, not a trade signal on its own.",
            color = Muted, fontSize = 11.sp,
        )
    }
}

@Composable
private fun VerdictCard(v: Valuation) {
    val (label, color) = when (v.verdict) {
        Verdict.BUY -> "Buy" to Good
        Verdict.SELL -> "Sell" to Bad
        Verdict.NEUTRAL -> "Fairly valued" to TextMain
        Verdict.UNRATED -> "Not rated" to Muted
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardBg).padding(14.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(label, color = color, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            v.lynchPeg?.let {
                Text(String.format(Locale.US, "PEG %.2f", it), color = color, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        val peg = v.lynchPeg
        if (peg == null) {
            Text(unratedReason(v), color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            return@Column
        }
        Spacer(Modifier.height(12.dp))
        PegScale(peg)
    }
}

private fun unratedReason(v: Valuation): String = when {
    v.forwardPe == null -> "Yahoo has no forward P/E for it, usually because there's no earnings forecast."
    v.growth == null -> "Yahoo has no earnings-growth estimate for it."
    else -> "Expected growth plus dividend yield is zero or negative, so the PEG can't be worked out."
}

/** 0–3 scale: Buy zone under 1, fair 1–2, Sell over 2, with a marker at this stock's PEG. */
@Composable
private fun PegScale(peg: Double) {
    val max = 3.0
    Canvas(Modifier.fillMaxWidth().height(22.dp)) {
        val w = size.width
        val barTop = size.height * 0.35f
        val barH = size.height * 0.4f
        fun x(p: Double) = (p.coerceIn(0.0, max) / max).toFloat() * w
        drawRect(Good.copy(alpha = 0.35f), topLeft = Offset(0f, barTop), size = Size(x(1.0), barH))
        drawRect(Muted.copy(alpha = 0.25f), topLeft = Offset(x(1.0), barTop), size = Size(x(2.0) - x(1.0), barH))
        drawRect(Bad.copy(alpha = 0.35f), topLeft = Offset(x(2.0), barTop), size = Size(w - x(2.0), barH))
        val mx = x(peg)
        drawCircle(TextMain, radius = size.height * 0.32f, center = Offset(mx, barTop + barH / 2))
    }
    Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
        Text("0", color = Muted, fontSize = 10.sp, modifier = Modifier.weight(1f))
        Text("1.0", color = Muted, fontSize = 10.sp, modifier = Modifier.weight(1f))
        Text("2.0", color = Muted, fontSize = 10.sp, modifier = Modifier.weight(1f))
        Text("3+", color = Muted, fontSize = 10.sp)
    }
}

// ---------------------------------------------------------------- 52-week range

/** Where today's price sits between the 52-week low and high, for any holding Yahoo knows. */
internal fun LazyListScope.rangeItems(h: Holding, v: Valuation?) {
    if (v == null) return
    val hi = v.high52 ?: return
    val lo = v.low52 ?: return
    if (hi <= lo) return
    val price = h.marketPrice ?: v.price ?: return
    val fromHigh = (price / hi - 1) * 100
    val fromLow = (price / lo - 1) * 100
    val position = ((price - lo) / (hi - lo)).coerceIn(0.0, 1.0)

    item { SectionLabel("52-week range") }
    item {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardBg).padding(14.dp)) {
            Canvas(Modifier.fillMaxWidth().height(18.dp)) {
                val barTop = size.height * 0.35f
                val barH = size.height * 0.3f
                drawRect(Muted.copy(alpha = 0.3f), topLeft = Offset(0f, barTop), size = Size(size.width, barH))
                val x = (position * size.width).toFloat()
                drawRect(Good.copy(alpha = 0.6f), topLeft = Offset(0f, barTop), size = Size(x, barH))
                drawCircle(TextMain, radius = size.height * 0.4f, center = Offset(x, barTop + barH / 2))
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text(Fmt.money(lo, cents = true), color = Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text(Fmt.money(hi, cents = true), color = Muted, fontSize = 12.sp)
            }
        }
    }
    item {
        StatCard(
            listOf(
                "52-week high" to plain(Fmt.money(hi, cents = true)),
                "Below the high" to colored(String.format(Locale.US, "%.1f%%", fromHigh), fromHigh.takeIf { it < -0.05 }),
                "52-week low" to plain(Fmt.money(lo, cents = true)),
                "Above the low" to colored(String.format(Locale.US, "+%.1f%%", fromLow), fromLow),
                "Position in range" to plain(String.format(Locale.US, "%.0f%%", position * 100)),
            )
        )
    }
    item {
        Text(
            "From Yahoo Finance, checked ${CHECKED.format(java.util.Date(v.fetchedAt))}, against today's price of " +
                "${Fmt.money(price, cents = true)}. 0% is at the low, 100% at the high.",
            color = Muted, fontSize = 11.sp,
        )
    }
}
