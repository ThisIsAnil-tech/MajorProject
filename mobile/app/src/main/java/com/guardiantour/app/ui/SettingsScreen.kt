package com.guardiantour.app.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.Manifest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.guardiantour.app.AppContainer
import com.guardiantour.app.gateway.GatewayService
import com.guardiantour.app.service.MonitoringService

@SuppressLint("BatteryLife")
@Composable
fun SettingsScreen(c: AppContainer, onDone: (() -> Unit)? = null, onContacts: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    var url by remember { mutableStateOf(c.session.serverUrl) }
    var gwNumber by remember { mutableStateOf(c.session.gatewayNumber ?: "") }
    var gwMode by remember { mutableStateOf(c.session.gatewayMode) }
    var gwToken by remember { mutableStateOf(c.session.gatewayToken ?: "") }
    val smsPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val ok = res.values.all { it }
        gwMode = ok; c.session.gatewayMode = ok
        if (ok) GatewayService.start(ctx)
    }
    val pm = ctx.getSystemService(PowerManager::class.java)
    val user by c.session.user.collectAsState()
    val loggedIn = user != null

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Settings", style = MaterialTheme.typography.titleLarge)
        var saved by remember { mutableStateOf(false) }
        if (onContacts != null) OutlinedButton(onClick = onContacts, modifier = Modifier.fillMaxWidth()) { Text("👥 Emergency contacts") }
        OutlinedTextField(url, { url = it }, label = { Text("Server URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(gwNumber, { gwNumber = it.filter { ch -> ch.isDigit() || ch == '+' } },
            label = { Text("SMS gateway number (filled in from the server)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Button(onClick = {
            c.session.serverUrl = url
            c.session.gatewayNumber = gwNumber.ifBlank { null }
            saved = true
            onDone?.invoke()
        }, modifier = Modifier.fillMaxWidth()) { Text("Save") }
        if (saved) Text("✓ Saved", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)

        var meshRelay by remember { mutableStateOf(c.session.meshRelay) }
        Text("Help nearby tourists (mesh)", style = MaterialTheme.typography.titleMedium)
        Text(
            "While monitoring is on, your phone passes other tourists' SOS over Bluetooth/Wi-Fi to a phone that has signal. " +
                "Packets are signed and cannot be read for anything but delivery. Uses extra battery.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Relay SOS for others", modifier = Modifier.weight(1f))
            Switch(checked = meshRelay, onCheckedChange = { meshRelay = it; c.session.meshRelay = it })
        }

        var fieldLog by remember { mutableStateOf(com.guardiantour.app.eval.FieldTest.isOn(ctx)) }
        var fieldLines by remember { mutableStateOf(com.guardiantour.app.eval.FieldTest.lines(ctx)) }
        Text("Field test (evaluation)", style = MaterialTheme.typography.titleMedium)
        Text(
            "Records timings, delivery tiers, battery level and mesh events on this phone for the project evaluation " +
                "(docs/evaluation.md). No audio is recorded. Export the log and analyse it on a computer.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Field-test logging ($fieldLines entries)", modifier = Modifier.weight(1f))
            Switch(checked = fieldLog, onCheckedChange = {
                fieldLog = it; com.guardiantour.app.eval.FieldTest.setOn(ctx, it)
                fieldLines = com.guardiantour.app.eval.FieldTest.lines(ctx)
            })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                com.guardiantour.app.eval.FieldTest.exportIntent(ctx)?.let {
                    ctx.startActivity(Intent.createChooser(it, "Export field-test log"))
                }
            }) { Text("Export log") }
            OutlinedButton(onClick = { com.guardiantour.app.eval.FieldTest.clear(ctx); fieldLines = 0 }) { Text("Clear log") }
        }

        Text("SMS gateway mode", style = MaterialTheme.typography.titleMedium)
        Text(
            "Turn this on only on the spare phone whose SIM number is the gateway number. It forwards every SOS SMS it receives to the server and sends the alert SMS to tourists' emergency contacts.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("This phone is the SMS gateway", modifier = Modifier.weight(1f))
            Switch(checked = gwMode, onCheckedChange = { on ->
                if (on) {
                    smsPerm.launch(arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS))
                } else {
                    gwMode = false; c.session.gatewayMode = false; GatewayService.stop(ctx)
                }
            })
        }
        if (gwMode) {
            OutlinedTextField(gwToken, { gwToken = it }, label = { Text("Gateway token (SMS_GATEWAY_TOKEN on the server)") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { c.session.gatewayToken = gwToken; GatewayService.start(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Save token") }
            Text(c.session.gatewayStatus, style = MaterialTheme.typography.bodySmall)
        }

        if (!pm.isIgnoringBatteryOptimizations(ctx.packageName)) {
            Text(
                "Some phones (Xiaomi, OPPO, realme…) stop background apps to save battery. Allow GuardianTour to run in the background so monitoring keeps working.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(onClick = {
                ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
            }, modifier = Modifier.fillMaxWidth()) { Text("Allow background running") }
        }
        if (loggedIn) {
            OutlinedButton(onClick = {
                MonitoringService.stop(ctx); c.session.signOut(); onDone?.invoke()
            }, modifier = Modifier.fillMaxWidth()) { Text("Log out") }
        }
    }
}
