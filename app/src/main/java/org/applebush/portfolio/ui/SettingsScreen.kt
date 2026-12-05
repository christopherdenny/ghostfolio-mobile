package org.applebush.portfolio.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.launch
import org.applebush.portfolio.data.Config
import org.applebush.portfolio.data.GhostfolioClient
import org.applebush.portfolio.data.Repository
import org.applebush.portfolio.data.Store
import org.applebush.portfolio.widget.PortfolioWidget
import org.applebush.portfolio.work.RefreshWorker

@Composable
fun SettingsScreen(store: Store, isSetup: Boolean, onDone: () -> Unit, onBack: (() -> Unit)?) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val existing = remember { store.config() }

    var url by remember { mutableStateOf(existing?.baseUrl ?: "http://192.168.5.51:3333") }
    var token by remember { mutableStateOf("") }
    var cfId by remember { mutableStateOf(existing?.cfClientId ?: "") }
    var cfSecret by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    var hideWidget by remember { mutableStateOf(store.hideWidgetAmounts) }
    var secure by remember { mutableStateOf(store.blockScreenshots) }
    var dim by remember { mutableStateOf(store.dimOvernight) }
    var kiosk by remember { mutableStateOf(store.kioskLauncher) }
    var avKey by remember { mutableStateOf("") }
    var avSaved by remember { mutableStateOf(store.alphaVantageKey != null) }

    if (onBack != null) BackHandler(onBack = onBack)

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (isSetup) "Connect to Ghostfolio" else "Settings",
                fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TextMain,
                modifier = Modifier.weight(1f),
            )
            if (onBack != null) TextButton(onClick = onBack) { Text("Done") }
        }

        OutlinedTextField(
            value = url, onValueChange = { url = it },
            label = { Text("Ghostfolio address") },
            supportingText = { Text("LAN or Tailscale: http://IP:3333 · Internet: https:// only") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = token, onValueChange = { token = it },
            label = { Text("Security token") },
            placeholder = { if (existing != null) Text("Saved. Leave blank to keep it") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )

        Text("Cloudflare Access (optional)", color = Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Text(
            "Only if you reach Ghostfolio through a Cloudflare tunnel with Access in front of it. " +
                "Leave both blank on the LAN or over Tailscale.",
            color = Muted, fontSize = 12.sp,
        )
        OutlinedTextField(
            value = cfId, onValueChange = { cfId = it },
            label = { Text("CF-Access-Client-Id") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = cfSecret, onValueChange = { cfSecret = it },
            label = { Text("CF-Access-Client-Secret") },
            placeholder = { if (existing?.cfClientSecret?.isNotBlank() == true) Text("Saved. Leave blank to keep it") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )

        message?.let { ErrorCard(it) }

        Button(
            enabled = !busy,
            onClick = {
                scope.launch {
                    busy = true
                    message = null
                    try {
                        val cfg = Config(
                            baseUrl = GhostfolioClient.parseBase(url).toString().trimEnd('/'),
                            accessToken = token.trim().ifBlank { existing?.accessToken ?: "" },
                            cfClientId = cfId.trim(),
                            cfClientSecret = if (cfId.isBlank()) ""
                                             else cfSecret.trim().ifBlank { existing?.cfClientSecret ?: "" },
                        )
                        if (cfg.accessToken.isBlank()) throw IllegalArgumentException("Enter the security token.")
                        // Prove it works before saving anything.
                        val snap = Repository(GhostfolioClient(cfg)).snapshot()
                        store.saveConfig(cfg)
                        store.saveSnapshot(snap)
                        store.lastError = null
                        Repository.reset()
                        RefreshWorker.schedule(ctx)
                        PortfolioWidget().updateAll(ctx)
                        onDone()
                    } catch (e: Exception) {
                        message = e.message ?: e.javaClass.simpleName
                    } finally {
                        busy = false
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "Testing…" else "Test and save") }

        if (isSetup) return@Column

        Spacer(Modifier.height(8.dp))
        Text("Dividend estimates (optional)", color = Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Text(
            "An Alpha Vantage API key lets the Dividends tab estimate the next 12 months from each holding's " +
                "dividend history. The free key allows 25 lookups a day, so each holding is checked about once a week. " +
                "Only ticker symbols are sent to Alpha Vantage, never amounts or share counts.",
            color = Muted, fontSize = 12.sp,
        )
        OutlinedTextField(
            value = avKey, onValueChange = { avKey = it },
            label = { Text("Alpha Vantage API key") },
            placeholder = { if (avSaved) Text("Saved. Leave blank to keep it") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = avKey.isNotBlank(),
                onClick = {
                    store.alphaVantageKey = avKey
                    avKey = ""
                    avSaved = true
                },
            ) { Text("Save key") }
            if (avSaved) {
                OutlinedButton(onClick = {
                    store.alphaVantageKey = null
                    avSaved = false
                }) { Text("Remove key") }
            }
        }

        Spacer(Modifier.height(8.dp))
        Text("Privacy and display", color = Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        ToggleRow("Hide dollar amounts on the widget", "Shows percentages only on the home screen", hideWidget) {
            hideWidget = it
            store.hideWidgetAmounts = it
            scope.launch { PortfolioWidget().updateAll(ctx) }
        }
        ToggleRow("Block screenshots", "Keeps balances out of screenshots and the recent-apps view", secure) {
            secure = it
            store.blockScreenshots = it
        }
        ToggleRow("Dim display mode overnight", "8 pm to 6 am, so a bedside or basement tablet isn't a lamp", dim) {
            dim = it
            store.dimOvernight = it
        }
        ToggleRow(
            "Use as tablet home screen",
            "Dedicated tablet only. Lets Android offer display mode as the launcher; long-press it to reach the app",
            kiosk,
        ) {
            kiosk = it
            store.kioskLauncher = it
            setKioskLauncher(ctx, it)
        }

        OutlinedButton(
            onClick = { ctx.startActivity(Intent(ctx, DisplayActivity::class.java)) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Open display mode") }

        Spacer(Modifier.height(16.dp))
        OutlinedButton(
            onClick = {
                store.clearAll()
                Repository.reset()
                RefreshWorker.cancel(ctx)
                setKioskLauncher(ctx, false)
                store.kioskLauncher = false
                scope.launch { PortfolioWidget().updateAll(ctx) }
                onDone()
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Sign out and erase saved data", color = Bad) }
    }
}

@Composable
private fun ToggleRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = TextMain, fontSize = 15.sp)
            Text(detail, color = Muted, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private fun setKioskLauncher(ctx: Context, enabled: Boolean) {
    ctx.packageManager.setComponentEnabledSetting(
        ComponentName(ctx, "org.applebush.portfolio.KioskHome"),
        if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
        PackageManager.DONT_KILL_APP,
    )
}
