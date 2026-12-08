package org.applebush.portfolio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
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
import org.applebush.portfolio.data.Account
import org.applebush.portfolio.data.AlphaVantage
import org.applebush.portfolio.data.AccountDividends
import org.applebush.portfolio.data.Range
import org.applebush.portfolio.data.RangePerformance
import org.applebush.portfolio.data.Holding
import org.applebush.portfolio.data.HoldingExtra
import org.applebush.portfolio.data.Repository
import org.applebush.portfolio.data.Store
import org.applebush.portfolio.data.Valuation
import org.applebush.portfolio.data.Yahoo
import java.util.Locale

// ---------------------------------------------------------------- one holding

/**
 * Everything Ghostfolio's holdings list already sends for this position, plus a best-effort
 * price chart from the single-holding endpoint. [inAccount] is set when opened from an account,
 * because then the quantity, cost and value are for that account only.
 */
@Composable
fun HoldingDetail(h: Holding, inAccount: String?) {
    val ctx = LocalContext.current
    var extra by remember(h.symbol, h.dataSource) { mutableStateOf<HoldingExtra?>(null) }
    var extraTried by remember(h.symbol, h.dataSource) { mutableStateOf(false) }

    LaunchedEffect(h.symbol, h.dataSource) {
        extra = runCatching { Repository.get(ctx)?.holdingExtra(h) }.getOrNull()
        extraTried = true
    }

    // Yahoo summary (Buy/Sell analysis and 52-week range): cached result straight away, refreshed if
    // over a day old. Funds and ETFs are looked up too, for their 52-week range.
    var valuation by remember(h.symbol) { mutableStateOf<Valuation?>(null) }
    var valuationError by remember(h.symbol) { mutableStateOf<String?>(null) }
    LaunchedEffect(h.symbol) {
        if (!AlphaVantage.eligible(h)) return@LaunchedEffect
        val store = Store(ctx)
        valuation = store.valuationCache().entries[h.symbol]
        try {
            valuation = Yahoo.one(store, h.symbol)
        } catch (e: Exception) {
            valuationError = e.message ?: e.javaClass.simpleName
        }
    }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Column(Modifier.padding(bottom = 8.dp)) {
                h.name?.let {
                    Text(it, color = Muted, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Text(Fmt.money(h.value), fontSize = 32.sp, fontWeight = FontWeight.Bold, color = TextMain)
                Text(
                    if (h.moved) "${Fmt.change(h.dayUsd)}   ${Fmt.pct(h.dayPct)} today"
                    else if (h.isFund) "Prices at the close" else "Unchanged today",
                    color = if (h.moved) gainColor(h.dayUsd) else Muted,
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                )
                if (inAccount != null) {
                    Spacer(Modifier.height(4.dp))
                    Text("In $inAccount only", color = Warn, fontSize = 12.sp)
                }
            }
        }

        // Price history (only if this Ghostfolio version exposes the single-holding endpoint)
        val prices = extra?.prices.orEmpty()
        if (prices.size >= 2) {
            item { SectionLabel("Price history") }
            item { LineChart(prices, Modifier.fillMaxWidth().padding(bottom = 8.dp)) }
        } else if (!extraTried) {
            item { Text("Loading price history…", color = Muted, fontSize = 12.sp) }
        }

        item { SectionLabel("Position") }
        item {
            StatCard(
                listOf(
                    "Price" to plain(h.marketPrice?.let { Fmt.money(it, cents = true) }),
                    "Quantity" to plain(h.quantity?.let { qty(it) }),
                    "Average cost" to plain(h.avgCost?.let { Fmt.money(it, cents = true) }),
                    "Cost basis" to plain(Fmt.money(h.investment)),
                    "Market value" to plain(Fmt.money(h.value)),
                )
            )
        }

        item { SectionLabel("Return") }
        item {
            StatCard(
                listOf(
                    "Unrealized gain" to colored(Fmt.change(h.unrealized), h.unrealized),
                    "Unrealized return" to colored(Fmt.pct(h.unrealizedPct), h.unrealized),
                    "Dividends received" to plain(h.dividend?.takeIf { it > 0 }?.let { Fmt.money(it, cents = true) }),
                ),
            )
        }
        item {
            Text(
                "Unrealized = market value − cost basis. Dividends and fees are not included.",
                color = Muted, fontSize = 11.sp,
            )
        }

        rangeItems(h, valuation)
        valuationItems(h, valuation, valuationError.takeIf { valuation == null })

        item { SectionLabel("Classification") }
        item {
            StatCard(
                listOfNotNull(
                    "Symbol" to plain(h.symbol),
                    "Asset class" to plain(listOfNotNull(h.assetClass, h.assetSubClass).joinToString(" · ").ifBlank { null }),
                    "Sector" to plain(if (h.isDiversified) "Diversified" else h.sector),
                    h.allocation?.takeIf { inAccount == null }
                        ?.let { "Share of portfolio" to plain(String.format(Locale.US, "%.2f%%", it * 100)) },
                    h.currency?.let { "Currency" to plain(it) },
                    extra?.firstBuyDate?.let { "First bought" to plain(it) },
                    extra?.activityCount?.takeIf { it > 0 }?.let { "Activities" to plain(it.toString()) },
                    h.dataSource?.let { "Data source" to plain(it) },
                )
            )
        }
    }
}

/** Value text with an optional colour, so StatCard can show gains in green/red. */
internal data class Styled(val text: String, val color: Color?)

internal fun plain(text: String?) = Styled(text ?: "--", null)
internal fun colored(text: String, v: Double?) = Styled(text, if (v == null) null else gainColor(v))

@Composable
internal fun StatCard(rows: List<Pair<String, Styled>>) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardBg).padding(horizontal = 14.dp)) {
        rows.forEachIndexed { i, (label, value) ->
            if (i > 0) HorizontalDivider(color = Bg, thickness = 1.dp)
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, color = Muted, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Text(value.text, color = value.color ?: TextMain, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

private fun qty(q: Double): String =
    if (q == Math.floor(q)) String.format(Locale.US, "%,.0f", q) else String.format(Locale.US, "%,.4f", q).trimEnd('0')

@Composable
internal fun SectionLabel(text: String) {
    Text(
        text.uppercase(), color = Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.5.sp, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
    )
}

// ---------------------------------------------------------------- one account

@Composable
fun AccountHoldings(account: Account, onOpen: (Holding) -> Unit) {
    val ctx = LocalContext.current
    var list by remember(account.id) { mutableStateOf<List<Holding>?>(null) }
    var error by remember(account.id) { mutableStateOf<String?>(null) }
    var perf by remember(account.id) { mutableStateOf<RangePerformance?>(null) }
    var divs by remember(account.id) { mutableStateOf<AccountDividends?>(null) }

    LaunchedEffect(account.id) {
        val repo = Repository.get(ctx) ?: return@LaunchedEffect
        val id = account.id ?: return@LaunchedEffect
        try {
            list = repo.accountHoldings(id)
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
        // Extras: each is optional and fails quietly.
        perf = runCatching { repo.performance(Range.MAX, id) }.getOrNull()
        divs = runCatching { repo.dividendsByAccount()[id] }.getOrNull()
    }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Column(Modifier.padding(bottom = 8.dp)) {
                account.platform?.let { Text(it, color = Muted, fontSize = 14.sp) }
                Text(Fmt.money(account.value), fontSize = 32.sp, fontWeight = FontWeight.Bold, color = TextMain)
                val l = list
                if (l != null) {
                    val day = l.mapNotNull { it.dayUsd }.sum()
                    val gain = l.mapNotNull { it.unrealized }.sum()
                    Text(
                        "${Fmt.change(day)} today", color = gainColor(day),
                        fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "${Fmt.change(gain)} unrealized · ${l.size} holding${if (l.size == 1) "" else "s"}",
                        color = Muted, fontSize = 13.sp,
                    )
                }
            }
        }
        error?.let { item { ErrorCard(it) } }
        val p = perf
        val d = divs
        if (p != null || d != null) {
            item {
                StatCard(
                    listOfNotNull(
                        p?.netPerformance?.let { "Gain since the start" to colored(Fmt.change(it), it) },
                        p?.netPerformancePct?.let { "Time-weighted return" to colored(Fmt.pct(it), it) },
                        p?.simplePct?.let { "Simple gain on cost" to colored(Fmt.pct(it), it) },
                        d?.let { "Dividends, last 12 months" to plain(Fmt.money(it.last12, cents = it.last12 < 1000)) },
                        d?.takeIf { it.allTime > it.last12 }?.let { "Dividends, all time" to plain(Fmt.money(it.allTime)) },
                    )
                )
            }
        }
        val l = list
        if (l == null) {
            if (error == null) item { Text("Loading…", color = Muted) }
            return@LazyColumn
        }
        if (l.isEmpty()) item { Text("No holdings in this account", color = Muted) }
        val total = account.value.takeIf { it > 0 } ?: 1.0
        items(l) { h ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardBg)
                    .clickable { onOpen(h) }.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(h.symbol, fontWeight = FontWeight.Bold, color = TextMain, maxLines = 1)
                    Text(
                        listOfNotNull(h.name, String.format(Locale.US, "%.1f%% of account", h.value / total * 100))
                            .joinToString(" · "),
                        color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(Fmt.money(h.value), fontWeight = FontWeight.Bold, color = TextMain)
                    Text(
                        if (h.moved) "${Fmt.change(h.dayUsd)}  ${Fmt.pct(h.dayPct)}"
                        else if (h.isFund) "prices at close" else "unchanged",
                        color = if (h.moved) gainColor(h.dayUsd) else Muted, fontSize = 12.sp,
                    )
                }
            }
        }
    }
}
