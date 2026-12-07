package org.applebush.portfolio.ui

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
