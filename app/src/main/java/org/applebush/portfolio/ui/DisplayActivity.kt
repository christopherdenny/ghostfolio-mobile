package org.applebush.portfolio.ui

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import org.applebush.portfolio.data.Market
import org.applebush.portfolio.data.Repository
import org.applebush.portfolio.data.Session
import org.applebush.portfolio.data.Snapshot
import org.applebush.portfolio.data.Store

/**
 * Full-screen, always-on portfolio view for a tablet (the Fire 7) or a spare phone on a stand.
 * Same layout idea as the Turing desk screen: total and today's change on top, then today's
 * movers by dollar impact. Long-press anywhere to open the full app.
 */
class DisplayActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        // Launched as the tablet's home screen: Back has nowhere to go, so ignore it.
        if (intent?.hasCategory(Intent.CATEGORY_HOME) == true) {
            onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = Unit
            })
        }
        setContent {
            PortfolioTheme {
                DisplayScreen(
                    onLongPress = { startActivity(Intent(this, MainActivity::class.java)) },
                    setDim = ::setDim,
                )
            }
        }
    }

    private fun setDim(dim: Boolean) {
        val target = if (dim) 0.02f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        if (window.attributes.screenBrightness != target) {
            window.attributes = window.attributes.apply { screenBrightness = target }
        }
    }
}

@Composable
private fun DisplayScreen(onLongPress: () -> Unit, setDim: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val store = remember { Store(ctx) }
    var snap by remember { mutableStateOf<Snapshot?>(store.snapshot()) }
    var error by remember { mutableStateOf<String?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // Poll loop. Waits in 30 s steps so a session change (e.g. 9:30 open) triggers a poll right away.
    LaunchedEffect(Unit) {
        while (true) {
            val repo = Repository.get(ctx)
            if (repo == null) {
                error = "Not connected. Long-press to open the app."
            } else {
                try {
                    val s = repo.snapshot()
                    store.saveSnapshot(s)
                    snap = s
                    error = null
                } catch (e: Exception) {
                    error = e.message ?: e.javaClass.simpleName
                }
            }
            val started = Market.session()
            val budget = Market.displayPollSeconds(started) * 1000L
            var waited = 0L
            while (waited < budget && Market.session() == started) {
                delay(30_000)
                waited += 30_000
            }
        }
    }
    // Clock for the staleness colour and overnight dimming.
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            setDim(store.dimOvernight && Market.isNight())
            delay(30_000)
        }
    }

    val session = Market.session()
    val s = snap
    val stale = s == null || (session == Session.OPEN && now - s.fetchedAt > Market.staleAfterMillis(session))

    BoxWithConstraints(
        Modifier.fillMaxSize()
            .background(Bg)
            .pointerInput(Unit) { detectTapGestures(onLongPress = { onLongPress() }) }
            .padding(20.dp),
    ) {
        val screenH = maxHeight   // captured here: maxHeight is not visible inside Row/Column scopes
        val landscape = maxWidth > screenH
        val short = if (landscape) maxHeight else maxWidth
        val big = (short.value * 0.15f).coerceIn(28f, 96f).sp
        val mid = (short.value * 0.055f).coerceIn(14f, 34f).sp
        val row = (short.value * 0.045f).coerceIn(13f, 28f)
        val rowH = (row * 1.9f).dp

        if (s == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(error ?: "Connecting…", color = Muted, fontSize = mid)
            }
            return@BoxWithConstraints
        }

        val header: @Composable () -> Unit = {
            Column {
                Text("PORTFOLIO", color = Muted, fontSize = (row * 0.8f).sp, letterSpacing = 1.sp)
                Text(
                    Fmt.money(s.total), color = if (stale) Warn else TextMain,
                    fontSize = big, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1,
                )
                val up = (s.dayUsd ?: 0.0) >= 0
                Text(
                    "${if (up) "▲" else "▼"} ${Fmt.change(s.dayUsd)}  ${Fmt.pct(s.dayPct)} today",
                    color = gainColor(s.dayUsd), fontSize = mid, fontWeight = FontWeight.Bold, maxLines = 1,
                )
            }
        }
        val footer: @Composable () -> Unit = {
            Column {
                Row(Modifier.fillMaxWidth()) {
                    Text("● ${session.label}", color = if (session.live) Good else Muted, fontSize = (row * 0.8f).sp)
                    Spacer(Modifier.weight(1f))
                    Text("upd ${Fmt.time(s.fetchedAt)}", color = if (stale) Warn else Muted, fontSize = (row * 0.8f).sp)
                }
                val note = when {
                    error != null -> "Last poll failed: $error"
                    s.pricesDelayed != null -> s.pricesDelayed!!
                    s.flat > 0 && s.fundsWaiting == s.flat -> "${s.flat} fund(s) price at the close"
                    s.flat > 0 -> "${s.flat} unchanged today (${s.fundsWaiting} funds)"
                    else -> ""
                }
                if (note.isNotEmpty()) {
                    Text(note, color = if (error != null || s.pricesDelayed != null) Warn else Muted, fontSize = (row * 0.7f).sp, maxLines = 1)
                }
            }
        }

        if (landscape) {
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
                    header()
                    footer()
                }
                Spacer(Modifier.width(20.dp))
                Movers(s, Modifier.weight(1f).fillMaxHeight(), screenH, rowH, row)
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                header()
                Spacer(Modifier.height(16.dp))
                Movers(s, Modifier.weight(1f).fillMaxWidth(), screenH * 0.62f, rowH, row)
                Spacer(Modifier.height(12.dp))
                footer()
            }
        }
    }
}

@Composable
private fun Movers(s: Snapshot, modifier: Modifier, space: Dp, rowH: Dp, row: Float) {
    val count = ((space.value - 40f) / rowH.value).toInt().coerceIn(1, 15)
    Column(modifier.background(CardBg, RoundedCornerShape(14.dp)).padding(14.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text("TOP MOVERS", color = Muted, fontSize = (row * 0.75f).sp)
            Spacer(Modifier.weight(1f))
            Text("today", color = Muted, fontSize = (row * 0.75f).sp)
        }
        Spacer(Modifier.height(6.dp))
        val movers = s.movers.take(count)
        if (movers.isEmpty()) {
            Text("No moves yet today", color = Muted, fontSize = row.sp)
        }
        movers.forEach { m ->
            val c = gainColor(m.dayUsd)
            Row(Modifier.fillMaxWidth().height(rowH), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(4.dp).height(rowH * 0.6f).background(c))
                Spacer(Modifier.width(10.dp))
                Text(
                    m.symbol.take(8), color = TextMain, fontSize = row.sp, fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f), maxLines = 1,
                )
                Text(Fmt.pct(m.dayPct), color = c, fontSize = (row * 0.9f).sp, fontFamily = FontFamily.Monospace)
                Spacer(Modifier.width(14.dp))
                Text(
                    Fmt.change(m.dayUsd), color = c, fontSize = row.sp, fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}
