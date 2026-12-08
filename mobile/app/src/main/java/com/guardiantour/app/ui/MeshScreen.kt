package com.guardiantour.app.ui

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedButton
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
import com.guardiantour.app.mesh.MeshRouter
import com.guardiantour.app.mesh.MeshService
import com.guardiantour.app.mesh.bluetoothOn
import kotlinx.coroutines.flow.update
import com.guardiantour.app.service.MonitorState
import java.text.DateFormat
import java.util.Date

@Composable
private fun Node(text: String, bg: Color, fg: Color) {
    Text(
        text, color = fg, fontWeight = FontWeight.SemiBold, fontSize = 12.sp,
        modifier = Modifier.clip(RoundedCornerShape(30.dp)).background(bg).border(1.dp, fg.copy(alpha = 0.3f), RoundedCornerShape(30.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

private fun peerName(id: String) = "Phone ${id.take(4).uppercase()}"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MeshScreen(c: AppContainer) {
    val g = LocalGt.current
    val ctx = LocalContext.current
    val s by MonitorState.flow.collectAsState()
    val link = rememberLink(c)
    var relay by remember { mutableStateOf(c.session.meshRelay) }
    fun retry() {
        MonitorState.flow.update { it.copy(meshProblem = null) }
        MeshService.start(ctx)
    }
    val enableBt = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { retry() }

    Column(Modifier.fillMaxWidth().background(g.bg)) {
        AppHeader(s.risk, s.riskUpdatedAt > 0)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            GtCard(
                "🕸️ Mesh networking",
                badge = {
                    when {
                        s.meshActive -> Badge("P2P_CLUSTER · on", Tone.GOOD)
                        s.meshProblem != null -> Badge("off", Tone.BAD)
                        else -> Badge("off")
                    }
                },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Relay SOS for other tourists", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(relay, { on -> relay = on; c.session.meshRelay = on; if (on && s.running) MeshService.start(ctx) }, colors = gtSwitchColors())
                }
                Text(
                    when {
                        s.meshActive -> "Bluetooth + Wi-Fi Direct are used to find nearby phones running GuardianTour. No internet needed."
                        s.meshProblem != null -> "Mesh is off: ${s.meshProblem}"
                        !s.running -> "Starts together with Automatic protection on the Safety Hub."
                        else -> "Starting… needs the Nearby devices permission and Bluetooth on."
                    },
                    style = MaterialTheme.typography.bodySmall, color = if (s.meshProblem != null) g.danger else g.textSecondary,
                )
                if (s.meshProblem != null && relay) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!bluetoothOn(ctx)) {
                            OutlinedButton(onClick = {
                                try {
                                    enableBt.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                                } catch (_: Exception) {
                                    ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                }
                            }) { Text("Turn on Bluetooth") }
                        }
                        OutlinedButton(onClick = { retry() }) { Text("Try again") }
                    }
                }
            }

            // ---- path to a phone with internet ----
            val best = s.meshPeers.firstOrNull()
            GtCard("📡 Path to gateway (A*)", badge = { Badge(s.meshMyHops?.let { "$it hop${if (it == 1) "" else "s"}" } ?: "no route",
                if (s.meshMyHops != null) Tone.GOOD else Tone.WARN) }) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Node("📍 You", g.dangerBg, g.danger)
                    when {
                        link.internet -> { Text("=", modifier = Modifier.align(Alignment.CenterVertically)); Node("🌐 Gateway (you have internet)", g.successBg, g.success) }
                        best != null && s.meshMyHops != null -> {
                            Text("→", modifier = Modifier.align(Alignment.CenterVertically))
                            Node("🔗 ${peerName(best.id)}", g.chip, g.primary)
                            val more = s.meshMyHops!! - 1
                            if (more > 0) {
                                Text("→", modifier = Modifier.align(Alignment.CenterVertically))
                                Node("… $more more hop${if (more == 1) "" else "s"}", g.chip, g.textSecondary)
                            }
                            Text("→", modifier = Modifier.align(Alignment.CenterVertically))
                            Node("🌐 Gateway", g.successBg, g.success)
                        }
                        else -> { Text("→", modifier = Modifier.align(Alignment.CenterVertically)); Node("❓ No gateway reachable yet", g.warningBg, g.warning) }
                    }
                }
                Text(
                    "Next hop = neighbour with the lowest cost f = hops so far + estimated hops to internet (paper Eq. 10). " +
                        "If it fails, the SOS is retried through the next-best neighbour after 60 s.",
                    style = MaterialTheme.typography.bodySmall, color = g.textSecondary,
                )
            }

            // ---- neighbours ----
            GtCard("🔗 Nearby phones", badge = { Badge("${s.meshPeers.size}") }) {
                if (s.meshPeers.isEmpty()) {
                    Text(if (s.meshActive) "🔍 Scanning… other phones need GuardianTour with mesh relay on." else "Mesh is off.",
                        color = g.textSecondary, style = MaterialTheme.typography.bodyMedium)
                }
                s.meshPeers.forEachIndexed { i, p -> PeerRow(p, isBest = i == 0) }
            }

            // ---- activity ----
            GtCard("📦 Relay activity") {
                InfoRow("SOS waiting to be passed on", "${s.meshWaiting}", if (s.meshWaiting > 0) Tone.WARN else Tone.GOOD)
                InfoRow("Delivered for others", "${s.meshRelayed}")
                InfoRow("Last relayed packet",
                    s.meshLastRelayAt?.let { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) } ?: "—")
                Text("Relayed SOS are signed by the sender's phone, so a relay cannot change them.",
                    style = MaterialTheme.typography.bodySmall, color = g.textSecondary)
            }
        }
    }
}

@Composable
private fun PeerRow(p: MeshRouter.Peer, isBest: Boolean) {
    val g = LocalGt.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (isBest) g.chip else g.bg)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("📱 ${peerName(p.id)}" + if (isBest) "  · next hop" else "", fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.bodyMedium)
            Text("cost f = ${p.cost}", style = MaterialTheme.typography.bodySmall, color = g.textSecondary)
        }
        when {
            p.hasConnectivity -> Badge("🌐 Internet", Tone.GOOD)
            p.hopsToGateway != null -> Badge("${p.hopsToGateway} hop${if (p.hopsToGateway == 1) "" else "s"} to internet", Tone.NEUTRAL)
            else -> Badge("no route", Tone.WARN)
        }
    }
}
