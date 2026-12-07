@file:OptIn(ExperimentalMaterial3Api::class)

package org.applebush.portfolio.ui

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBox
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.applebush.portfolio.data.Account
import org.applebush.portfolio.data.AccountDividends
import org.applebush.portfolio.data.Holding
import org.applebush.portfolio.data.Market
import org.applebush.portfolio.data.Range
import org.applebush.portfolio.data.RangePerformance
import org.applebush.portfolio.data.Repository
import org.applebush.portfolio.data.Snapshot
import org.applebush.portfolio.data.Store
import org.applebush.portfolio.widget.PortfolioWidget

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applySecureFlag()
        setContent { PortfolioTheme { App(onSecureChanged = ::applySecureFlag) } }
    }

    override fun onResume() {
        super.onResume()
        applySecureFlag()
    }

    /** FLAG_SECURE keeps balances out of screenshots and the recent-apps thumbnail. */
    private fun applySecureFlag() {
        if (Store(this).blockScreenshots) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}

@Composable
private fun App(onSecureChanged: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { Store(ctx) }
    var configured by remember { mutableStateOf(store.config() != null) }
    var showSettings by rememberSaveable { mutableStateOf(false) }

    if (!configured || showSettings) {
        SettingsScreen(
            store = store,
            isSetup = !configured,
            onDone = {
                configured = store.config() != null
                showSettings = false
                onSecureChanged()
            },
            onBack = if (configured) ({ showSettings = false; onSecureChanged() }) else null,
        )
    } else {
        Home(store, onSettings = { showSettings = true })
    }
}

private enum class Tab(val label: String, val icon: ImageVector) {
    TODAY("Today", Icons.Filled.Home),
    PERFORMANCE("Performance", Icons.Filled.DateRange),
    HOLDINGS("Holdings", Icons.Filled.List),
    BUYSELL("Buy/Sell", Icons.Filled.ThumbUp),
    DIVIDENDS("Dividends", DividendIcon),
    ACCOUNTS("Accounts", Icons.Filled.AccountBox),
}

@Composable
private fun Home(store: Store, onSettings: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(Tab.TODAY) }
    var snap by remember { mutableStateOf(store.snapshot()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableStateOf(0) }   // bumped by ↻ so tabs with their own data reload
    // Drill-down: an account's holdings, then one holding. Back pops one level at a time.
    var openAccount by remember { mutableStateOf<Account?>(null) }
    var openHolding by remember { mutableStateOf<Holding?>(null) }
    BackHandler(enabled = openHolding != null || openAccount != null) {
        if (openHolding != null) openHolding = null else openAccount = null
    }

    suspend fun load() {
        val repo = Repository.get(ctx) ?: return
        loading = true
        try {
            val s = repo.snapshot()
            store.saveSnapshot(s)
            store.lastError = null
            snap = s
            error = null
            PortfolioWidget().updateAll(ctx)
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        } finally {
            loading = false
        }
    }

    // Refresh now, then on the market-hours cadence while the app is open.
    LaunchedEffect(Unit) {
        while (true) {
            load()
            delay(Market.displayPollSeconds() * 1000L)
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Text(
                            openHolding?.symbol ?: openAccount?.name ?: tab.label,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        if (openHolding != null || openAccount != null) {
                            IconButton(onClick = {
                                if (openHolding != null) openHolding = null else openAccount = null
                            }) { Icon(Icons.Filled.ArrowBack, contentDescription = "Back") }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Bg),
                    actions = {
                        TextButton(onClick = { ctx.startActivity(Intent(ctx, DisplayActivity::class.java)) }) {
                            Text("Display")
                        }
                        IconButton(onClick = { refreshTick++; Repository.get(ctx)?.invalidate(); scope.launch { load() } }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh")
                        }
                        IconButton(onClick = onSettings) {
                            Icon(Icons.Filled.Settings, contentDescription = "Settings")
                        }
                    },
                )
                if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                else Spacer(Modifier.height(4.dp))
            }
        },
        bottomBar = {
            NavigationBar(containerColor = CardBg) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t; openHolding = null; openAccount = null },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = { Text(t.label, fontSize = 10.sp, maxLines = 1) },
                    )
                }
            }
        },
        containerColor = Bg,
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            val h = openHolding
            val a = openAccount
            when {
                h != null -> HoldingDetail(h, inAccount = a?.name)
                a != null -> AccountHoldings(a, onOpen = { openHolding = it })
                else -> when (tab) {
                    Tab.TODAY -> TodayTab(snap, error, onOpen = { openHolding = it })
                    Tab.PERFORMANCE -> PerformanceTab()
                    Tab.HOLDINGS -> HoldingsTab(snap, onOpen = { openHolding = it })
                    Tab.BUYSELL -> BuySellTab(snap, refreshTick, onOpen = { openHolding = it })
                    Tab.DIVIDENDS -> DividendsTab(snap, refreshTick, onOpen = { openHolding = it })
                    Tab.ACCOUNTS -> AccountsTab(onOpen = { openAccount = it })
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Today

@Composable
private fun TodayTab(snap: Snapshot?, error: String?, onOpen: (Holding) -> Unit) {
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (error != null) item { ErrorCard(error) }
        if (snap == null) {
            item { Text(if (error == null) "Loading…" else "No data yet", color = Muted) }
            return@LazyColumn
        }
        item {
            val session = Market.session()
            Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Text(Fmt.money(snap.total), fontSize = 36.sp, fontWeight = FontWeight.Bold, color = TextMain)
                val up = (snap.dayUsd ?: 0.0) >= 0
                Text(
                    "${if (up) "▲" else "▼"} ${Fmt.change(snap.dayUsd)}   ${Fmt.pct(snap.dayPct)} today",
                    color = gainColor(snap.dayUsd), fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "${session.label} · updated ${Fmt.time(snap.fetchedAt)}",
                    color = if (session.live) Good else Muted, fontSize = 12.sp,
                )
            }
        }
        snap.pricesDelayed?.let { msg ->
            item { Text(msg, color = Warn, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
        }
        item { SectionTitle("Top movers today") }
        val movers = snap.movers
        if (movers.isEmpty()) item { Text("No moves yet today", color = Muted) }
        items(movers) { m -> MoverRow(m, onClick = { onOpen(m) }) }
        if (snap.flat > 0) {
            item {
                Text(
                    if (snap.fundsWaiting == snap.flat) "${snap.flat} fund(s) price at the close"
                    else "${snap.flat} unchanged today (${snap.fundsWaiting} funds price at the close)",
                    color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun MoverRow(m: Holding, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardBg).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(m.symbol, fontWeight = FontWeight.Bold, color = TextMain, maxLines = 1)
            m.name?.let { Text(it, color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(Fmt.change(m.dayUsd), color = gainColor(m.dayUsd), fontWeight = FontWeight.Bold)
            Text(Fmt.pct(m.dayPct), color = gainColor(m.dayUsd), fontSize = 12.sp)
        }
    }
}

// ---------------------------------------------------------------- Performance

@Composable
private fun PerformanceTab() {
    val ctx = LocalContext.current
    var range by rememberSaveable { mutableStateOf(Range.YTD) }
    var data by remember { mutableStateOf<RangePerformance?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }

    LaunchedEffect(range) {
        val repo = Repository.get(ctx) ?: return@LaunchedEffect
        loading = true
        error = null
        try {
            data = repo.performance(range)
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        } finally {
            loading = false
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(Range.entries.toList()) { r ->
                FilterChip(selected = r == range, onClick = { range = r }, label = { Text(r.label) })
            }
        }
        Spacer(Modifier.height(12.dp))
        error?.let { ErrorCard(it); Spacer(Modifier.height(8.dp)) }
        val d = data
        if (d == null) {
            Text(if (loading) "Loading…" else "", color = Muted)
            return@Column
        }
        Text(Fmt.money(d.currentValue), fontSize = 30.sp, fontWeight = FontWeight.Bold, color = TextMain)
        Text(
            "${Fmt.change(d.netPerformance)}   ${Fmt.pct(d.netPerformancePct)}  (${range.label})",
            color = gainColor(d.netPerformance), fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(16.dp))
        LineChart(d.points, Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Text("Net worth over the range.", color = Muted, fontSize = 11.sp)
        Spacer(Modifier.height(12.dp))
        StatCard(
            listOfNotNull(
                "Gain (${range.label})" to colored(Fmt.change(d.netPerformance), d.netPerformance),
                "Time-weighted return" to colored(Fmt.pct(d.netPerformancePct), d.netPerformancePct),
                // On cost only makes sense measured from the start.
                if (range == Range.MAX) d.simplePct?.let { "Simple gain on cost" to colored(Fmt.pct(it), it) } else null,
            )
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Time-weighted return is Ghostfolio's return on average investment: it measures how the investments " +
                "did, and money going in or out doesn't move it. Simple gain on cost divides the total gain by what's " +
                "invested, so withdrawals skew it. Once RMDs and the house withdrawal start, go by the time-weighted figure.",
            color = Muted, fontSize = 11.sp,
        )
    }
}

// ---------------------------------------------------------------- Holdings

@Composable
private fun HoldingsTab(snap: Snapshot?, onOpen: (Holding) -> Unit) {
    var byToday by rememberSaveable { mutableStateOf(false) }
    if (snap == null) {
        Text("Loading…", color = Muted, modifier = Modifier.padding(16.dp))
        return
    }
    val list = if (byToday) snap.holdings.sortedByDescending { kotlin.math.abs(it.dayUsd ?: 0.0) }
               else snap.holdings
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = !byToday, onClick = { byToday = false }, label = { Text("By value") })
                FilterChip(selected = byToday, onClick = { byToday = true }, label = { Text("By today's move") })
            }
        }
        items(list) { h ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardBg).clickable { onOpen(h) }.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(h.symbol, fontWeight = FontWeight.Bold, color = TextMain, maxLines = 1)
                    Text(
                        listOfNotNull(h.name, h.allocation?.let { String.format(java.util.Locale.US, "%.1f%%", it * 100) })
                            .joinToString(" · "),
                        color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(Fmt.money(h.value), fontWeight = FontWeight.Bold, color = TextMain)
                    Text(
                        when {
                            h.moved -> "${Fmt.change(h.dayUsd)}  ${Fmt.pct(h.dayPct)}"
                            snap?.isDelayed(h) == true -> "price delayed"
                            h.isFund -> "prices at close"
                            else -> "unchanged"
                        },
                        color = when {
                            h.moved -> gainColor(h.dayUsd)
                            snap?.isDelayed(h) == true -> Warn
                            else -> Muted
                        },
                        fontSize = 12.sp,
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Accounts

@Composable
private fun AccountsTab(onOpen: (Account) -> Unit) {
    val ctx = LocalContext.current
    var accounts by remember { mutableStateOf<List<Account>?>(null) }
    var divs by remember { mutableStateOf<Map<String, AccountDividends>>(emptyMap()) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val repo = Repository.get(ctx) ?: return@LaunchedEffect
        try {
            accounts = repo.accounts()
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
        // Optional extra: if the activity list can't be read, rows just show no dividend line.
        divs = runCatching { repo.dividendsByAccount() }.getOrDefault(emptyMap())
    }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        error?.let { item { ErrorCard(it) } }
        val list = accounts
        if (list == null) {
            if (error == null) item { Text("Loading…", color = Muted) }
            return@LazyColumn
        }
        val total = list.sumOf { it.value }.takeIf { it > 0 } ?: 1.0
        items(list) { a ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardBg)
                    .clickable(enabled = a.id != null) { onOpen(a) }.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(a.name, fontWeight = FontWeight.Bold, color = TextMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(a.platform, String.format(java.util.Locale.US, "%.1f%%", a.value / total * 100)).joinToString(" · "),
                        color = Muted, fontSize = 11.sp,
                    )
                    a.id?.let { divs[it] }?.takeIf { it.last12 > 0 }?.let { d ->
                        Text("${Fmt.money(d.last12)} dividends, last 12 months", color = Good, fontSize = 11.sp)
                    }
                }
                Text(Fmt.money(a.value), fontWeight = FontWeight.Bold, color = TextMain)
            }
        }
    }
}

// ---------------------------------------------------------------- shared bits

@Composable
fun ErrorCard(message: String) {
    Text(
        message,
        color = TextMain,
        fontSize = 13.sp,
        modifier = Modifier.fillMaxWidth()
            .background(Bad.copy(alpha = 0.25f), RoundedCornerShape(8.dp))
            .padding(12.dp),
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(text.uppercase(), color = Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp)
}
