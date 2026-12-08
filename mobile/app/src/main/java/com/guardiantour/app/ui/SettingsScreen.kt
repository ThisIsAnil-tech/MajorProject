package com.guardiantour.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.sp
import com.guardiantour.app.R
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
 * Settings tab: the settings artwork, the account, and two sections only:
 * Emergency contacts and Custom (server, SMS, mesh and test options).
 */
@Composable
fun SettingsScreen(c: AppContainer) {
    val ctx = LocalContext.current
    val g = LocalGt.current
    val user by c.session.user.collectAsState()
    val s by MonitorState.flow.collectAsState()
    var section by rememberSaveable { mutableIntStateOf(0) }

    Column(Modifier.fillMaxSize().background(g.bg)) {
        AppHeader(s.risk, s.riskUpdatedAt > 0)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            GtCard(title = null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Image(
                        painterResource(R.drawable.settings_hero), contentDescription = null,
                        modifier = Modifier.size(84.dp).clip(RoundedCornerShape(22.dp)).background(g.chip).padding(10.dp),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Settings", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = g.text)
                        user?.let {
                            Text(it.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = g.primary)
                            Text(it.phone, fontSize = 12.sp, color = g.textSecondary)
                        }
                    }
                    BrochureButton()
                }
            }
            GtSegmented(listOf("👥 Emergency contacts", "⚙️ Custom"), section) { section = it }
            if (section == 0) ContactsContent(c) else CustomContent(c)

            if (user != null) {
                OutlinedButton(onClick = {
                    MonitoringService.stop(ctx); c.session.signOut()
                }, modifier = Modifier.fillMaxWidth()) { Text("Log out", color = g.danger, fontWeight = FontWeight.SemiBold) }
            }
            Text(
                "GuardianTour is an extra layer of safety, not a replacement for emergency services. In danger, call 112.",
                style = MaterialTheme.typography.bodySmall, color = g.textSecondary, modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

/** Custom page opened from the login / register screen. */
@Composable
fun CustomScreen(c: AppContainer, onDone: () -> Unit) {
    val g = LocalGt.current
    Column(Modifier.fillMaxSize().background(g.bg)) {
        SubPageHeader("Custom", onBack = onDone)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Image(
                    painterResource(R.drawable.settings_hero), contentDescription = null,
                    modifier = Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)).background(g.chip).padding(7.dp),
                )
                Hint("Backend server, SMS gateway and other options. Ask your organiser for the server address.")
            }
            CustomContent(c, onSaved = onDone)
        }
    }
}

/** Server, SMS gateway, mesh relay, background running and field-test log. */
@SuppressLint("BatteryLife")
@Composable
fun CustomContent(c: AppContainer, onSaved: (() -> Unit)? = null) {
    val ctx = LocalContext.current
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

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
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
                onSaved?.invoke()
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

    }
}
