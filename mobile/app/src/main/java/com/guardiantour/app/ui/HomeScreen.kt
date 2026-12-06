package com.guardiantour.app.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guardiantour.app.AppContainer
import com.guardiantour.app.service.MonitorState
import com.guardiantour.app.service.MonitoringService
import com.guardiantour.app.sos.Outbox
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(c: AppContainer, onContacts: () -> Unit, onSettings: () -> Unit) {
    val ctx = LocalContext.current
    val state by MonitorState.flow.collectAsState()
    val history by c.sosManager.history.collectAsState()
    val user by c.session.user.collectAsState()
    var hint by remember { mutableStateOf<String?>(null) }

    val perms = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        add(Manifest.permission.SEND_SMS) // Tier 2: SOS by SMS when there is no internet
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        addAll(com.guardiantour.app.mesh.NearbyMesh.requiredPermissions()) // Tier 3: mesh with nearby phones
    }.toTypedArray()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res[Manifest.permission.RECORD_AUDIO] == true || res[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            c.session.monitoringWanted = true
            MonitoringService.start(ctx)
        } else {
            hint = "Microphone or location permission is needed for automatic detection."
        }
    }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Hi ${user?.name ?: ""}", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = onContacts) { Text("Contacts") }
            TextButton(onClick = onSettings) { Text("Settings") }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Automatic protection", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Switch(checked = state.running, onCheckedChange = { on ->
                        if (on) launcher.launch(perms) else { c.session.monitoringWanted = false; MonitoringService.stop(ctx) }
                    })
                }
                when {
                    !state.running -> Text("Off — only the SOS button works.")
                    state.audioActive -> {
                        Text("Listening (on this phone only). Threshold ${"%.2f".format(state.threshold)} at risk ${state.risk}.")
                        LinearProgressIndicator(progress = { state.lastDistress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        Text("Last window: ${"%.2f".format(state.lastDistress)} ${state.lastLabel ?: ""} · ${state.lastInferenceMs} ms",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    else -> Text("Audio detection off: ${state.audioProblem ?: "starting…"}", color = MaterialTheme.colorScheme.error)
                }
                if (state.running) {
                    Text(
                        when {
                            !state.gpsActive -> "GPS stoppage check off (location permission needed)"
                            state.inZone != null -> "In high-risk zone \"${state.inZone}\" · not moved for ${state.stillCount} min"
                            else -> "GPS stoppage check on (only inside ${state.zonesCached} cached high-risk zones)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        when {
                            state.meshActive -> "Mesh on · ${state.meshNeighbours} phone(s) nearby" +
                                (if (state.meshWaiting > 0) " · relaying ${state.meshWaiting} SOS" else "") +
                                (if (state.meshRelayed > 0) " · helped deliver ${state.meshRelayed}" else "")
                            state.meshProblem != null -> "Mesh off: ${state.meshProblem}"
                            !c.session.meshRelay -> "Mesh relay off (Settings)"
                            else -> "Mesh starting… (needs Nearby devices permission and Bluetooth)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                hint?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Area risk: ${state.risk}/100", style = MaterialTheme.typography.titleMedium)
                state.zoneName?.let { Text("Inside high-risk zone: $it", color = MaterialTheme.colorScheme.error) }
                if (state.riskUpdatedAt > 0) Text("Updated ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(state.riskUpdatedAt))}",
                    style = MaterialTheme.typography.bodySmall)
            }
        }

        // Long press so a pocket tap cannot send an SOS.
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(180.dp).clip(CircleShape).background(SosRed)
                    .combinedClickable(onClick = { hint = "Press and hold to send SOS" }, onLongClick = { c.sosManager.sendNow() }),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("SOS", color = Color.White, fontSize = 44.sp, fontWeight = FontWeight.Bold)
                    Text("hold", color = Color.White)
                }
            }
        }
        OutlinedButton(
            onClick = { ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:112"))) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Call 112 (emergency services)") }

        if (history.isNotEmpty()) {
            Text("Recent SOS", style = MaterialTheme.typography.titleMedium)
            history.take(5).forEach { e ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(e.payload.createdAt * 1000))
                        Text("${e.payload.trigger.lowercase().replace('_', ' ')} · $time", fontWeight = FontWeight.Bold)
                        Text(
                            when (e.status) {
                                Outbox.PENDING -> if (e.smsSentAt != null) {
                                    "Sent by SMS (${e.smsCount}×) at ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(e.smsSentAt))} — confirmation when internet returns"
                                } else if (e.meshAcked) {
                                    "A nearby phone reports it delivered your SOS (mesh) — confirmation when you are back online"
                                } else if (e.meshAt != null) {
                                    "No internet or SMS — passing your SOS to nearby phones (mesh)…"
                                } else {
                                    "Waiting for network… (${e.lastError ?: "${e.attempts} attempts"})"
                                }
                                Outbox.SENT -> "Delivered (first via ${e.sentVia?.lowercase()})"
                                Outbox.CANCELLED -> "Cancelled — you marked yourself safe"
                                else -> "Rejected by server: ${e.lastError}"
                            },
                        )
                        if (e.status == Outbox.SENT || e.status == Outbox.PENDING) {
                            TextButton(onClick = { c.sosManager.markSafe(e.payload.sosId, c.api) }) { Text("I'm safe — cancel this SOS") }
                        }
                    }
                }
            }
        }
    }
}
