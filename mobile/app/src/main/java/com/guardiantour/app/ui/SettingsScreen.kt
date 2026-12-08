package com.guardiantour.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.guardiantour.app.AppContainer
import com.guardiantour.app.eval.FieldTest
import com.guardiantour.app.gateway.GatewayService
import com.guardiantour.app.service.MonitorState
import com.guardiantour.app.service.MonitoringService

/**
 * Settings as cards. Inside the tabs it shows the app header; opened from the login
 * screen ([onDone] set) it shows a title bar with a back arrow.
 */
@SuppressLint("BatteryLife")
@Composable
fun SettingsScreen(c: AppContainer, onDone: (() -> Unit)? = null, onContacts: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val g = LocalGt.current
    var url by remember { mutableStateOf(c.session.serverUrl) }
    var gwNumber by remember { mutableStateOf(c.session.gatewayNumber ?: "") }
    var gwMode by remember { mutableStateOf(c.session.gatewayMode) }
    var gwToken by remember { mutableStateOf(c.session.gatewayToken ?: "") }
    var saved by remember { mutableStateOf(false) }
    var tokenSaved by remember { mutableStateOf(false) }
    var meshRelay by remember { mutableStateOf(c.session.meshRelay) }
    var fieldLog by remember { mutableStateOf(FieldTest.isOn(ctx)) }
    var fieldLines by remember { mutableStateOf(FieldTest.lines(ctx)) }
    val smsPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val ok = res.values.all { it }
        gwMode = ok; c.session.gatewayMode = ok
        if (ok) GatewayService.start(ctx)
    }
    val pm = ctx.getSystemService(PowerManager::class.java)
    val user by c.session.user.collectAsState()
    val s by MonitorState.flow.collectAsState()

    Column(Modifier.fillMaxSize().background(g.bg)) {
        if (onDone != null) SubPageHeader("Settings", onBack = onDone) else AppHeader(s.risk, s.riskUpdatedAt > 0)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            user?.let { u ->
                GtCard("👤 Account", badge = { Badge("Logged in", Tone.GOOD) }) {
                    InfoRow("Name", u.name)
                    InfoRow("Phone", u.phone)
                    if (onContacts != null) {
                        OutlinedButton(onClick = onContacts, modifier = Modifier.fillMaxWidth()) { Text("👥 Emergency contacts") }
                    }
                }
            }

            GtCard("🌐 Server", badge = { if (saved) Badge("✓ Saved", Tone.GOOD) }) {
                Hint("Address of the GuardianTour backend, e.g. http://192.168.1.5:8000 on your laptop's Wi-Fi. The SMS gateway number is filled in from the server.")
                GtField(url, { url = it; saved = false }, "Server URL", keyboard = KeyboardType.Uri)
                GtField(
                    gwNumber, { gwNumber = it.filter { ch -> ch.isDigit() || ch == '+' }; saved = false },
                    "SMS gateway number", keyboard = KeyboardType.Phone,
                )
                Button(onClick = {
                    c.session.serverUrl = url.trim()
                    c.session.gatewayNumber = gwNumber.ifBlank { null }
                    saved = true
                    onDone?.invoke()
                }, modifier = Modifier.fillMaxWidth()) { Text("Save") }
            }

            GtCard("🕸️ Help nearby tourists", badge = { Badge(if (meshRelay) "on" else "off", if (meshRelay) Tone.GOOD else Tone.NEUTRAL) }) {
                SwitchRow(
                    "Relay SOS for others", meshRelay, { meshRelay = it; c.session.meshRelay = it },
                    subtitle = "While protection is on, your phone passes other tourists' signed SOS over Bluetooth / Wi-Fi " +
                        "to a phone with signal. Uses extra battery.",
                )
            }

            GtCard("📡 SMS gateway mode", badge = { Badge(if (gwMode) "this phone" else "off", if (gwMode) Tone.GOOD else Tone.NEUTRAL) }) {
                SwitchRow(
                    "This phone is the SMS gateway", gwMode,
                    { on ->
                        if (on) {
                            smsPerm.launch(arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS))
                        } else {
                            gwMode = false; c.session.gatewayMode = false; GatewayService.stop(ctx)
                        }
                    },
                    subtitle = "Only on the spare phone whose SIM is the gateway number. It forwards SOS SMS to the server " +
                        "and sends alert SMS to emergency contacts.",
                )
                if (gwMode) {
                    GtField(gwToken, { gwToken = it; tokenSaved = false }, "Gateway token (from the server .env)", password = true)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = {
                            c.session.gatewayToken = gwToken.trim(); GatewayService.start(ctx); tokenSaved = true
                        }) { Text("Save token") }
                        if (tokenSaved) Badge("✓ Saved", Tone.GOOD)
                    }
                    Hint(c.session.gatewayStatus)
                }
            }

            if (!pm.isIgnoringBatteryOptimizations(ctx.packageName)) {
                GtCard("🔋 Background running", badge = { Badge("action needed", Tone.WARN) }) {
                    Hint("Some phones (Xiaomi, OPPO, realme…) stop background apps to save battery. Allow GuardianTour to run in the background so monitoring keeps working.")
                    OutlinedButton(onClick = {
                        ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
                    }, modifier = Modifier.fillMaxWidth()) { Text("Allow background running") }
                }
            }

            GtCard("🧪 Field test (evaluation)", badge = { Badge("$fieldLines entries") }) {
                SwitchRow(
                    "Record field-test log", fieldLog,
                    { fieldLog = it; FieldTest.setOn(ctx, it); fieldLines = FieldTest.lines(ctx) },
                    subtitle = "Timings, delivery tiers, battery and mesh events for the evaluation (docs/evaluation.md). No audio is recorded.",
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = {
                        FieldTest.exportIntent(ctx)?.let { ctx.startActivity(Intent.createChooser(it, "Export field-test log")) }
                    }, modifier = Modifier.weight(1f)) { Text("Export log") }
                    OutlinedButton(onClick = { FieldTest.clear(ctx); fieldLines = 0 }, modifier = Modifier.weight(1f)) { Text("Clear log") }
                }
            }

            if (user != null) {
                OutlinedButton(onClick = {
                    MonitoringService.stop(ctx); c.session.signOut(); onDone?.invoke()
                }, modifier = Modifier.fillMaxWidth()) { Text("Log out", color = g.danger, fontWeight = FontWeight.SemiBold) }
            }
            Text(
                "GuardianTour is an extra layer of safety, not a replacement for emergency services. In danger, call 112.",
                style = MaterialTheme.typography.bodySmall, color = g.textSecondary, modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}
