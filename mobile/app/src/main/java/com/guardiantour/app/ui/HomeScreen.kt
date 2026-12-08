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
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guardiantour.app.AppContainer
import com.guardiantour.app.service.MonitorState
import com.guardiantour.app.service.MonitoringService
import com.guardiantour.app.sos.Outbox
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

private fun time(ms: Long) = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))

/** Which tier an SOS would use right now (paper Eq. 9: internet, then SMS, then mesh). */
data class Link(val internet: Boolean, val sms: Boolean)

@Composable
fun rememberLink(c: AppContainer): Link {
    var link by remember { mutableStateOf(Link(c.hasInternet(), c.smsReady())) }
    LaunchedEffect(Unit) { while (true) { link = Link(c.hasInternet(), c.smsReady()); delay(5_000) } }
    return link
}

@Composable
fun AppHeader(risk: Int, riskKnown: Boolean) {
    val g = LocalGt.current
    Row(
        Modifier.fillMaxWidth().background(g.surface).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "GuardianTour",
                style = TextStyle(
                    brush = Brush.linearGradient(listOf(Color(0xFF166B8F), Color(0xFF2B9BBE))),
                    fontFamily = Inter, fontWeight = FontWeight.ExtraBold, fontSize = 24.sp, letterSpacing = (-0.3).sp,
                ),
            )
            Text("Edge-AI · Offline SOS · Mesh", fontSize = 11.sp, color = g.textSecondary, fontWeight = FontWeight.SemiBold)
        }
        RiskPill(risk, riskKnown)
    }
    HorizontalDivider(color = g.border)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(c: AppContainer, onContacts: () -> Unit) {
    val ctx = LocalContext.current
    val g = LocalGt.current
    val state by MonitorState.flow.collectAsState()
    val history by c.sosManager.history.collectAsState()
    val user by c.session.user.collectAsState()
    var hint by remember { mutableStateOf<String?>(null) }
    var sosHint by remember { mutableStateOf<String?>(null) }
    val link = rememberLink(c)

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
            hint = null
        } else {
            hint = "Microphone or location permission is needed for automatic detection."
        }
    }

    Column(Modifier.fillMaxWidth().background(g.bg)) {
        AppHeader(state.risk, state.riskUpdatedAt > 0)
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Hi ${user?.name ?: ""} 👋", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = onContacts) { Text("👥 Contacts") }
            }

            // ---- three status tiles ----
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatusTile(
                    "🎙️", "Audio AI",
                    when { !state.running -> "Off"; state.audioActive -> "Listening"; else -> "Unavailable" },
                    when { !state.running -> Tone.NEUTRAL; state.audioActive -> Tone.GOOD; else -> Tone.BAD },
                )
                StatusTile(
                    "🌐", "Connectivity",
                    when {
                        link.internet -> "Level 1\nInternet"
                        link.sms -> "Level 2\nSMS"
                        state.meshActive && state.meshNeighbours > 0 -> "Level 3\nMesh"
                        else -> "No link"
                    },
                    when {
                        link.internet -> Tone.GOOD
                        link.sms || (state.meshActive && state.meshNeighbours > 0) -> Tone.WARN
                        else -> Tone.BAD
                    },
                )
                StatusTile(
                    "🕸️", "Mesh nodes",
                    if (state.meshActive) "${state.meshNeighbours}" else "Off",
                    when { !state.meshActive -> Tone.NEUTRAL; state.meshNeighbours > 0 -> Tone.GOOD; else -> Tone.WARN },
                )
            }

            // ---- protection switch ----
            GtCard(
                "🛡️ Automatic protection",
                badge = { Switch(checked = state.running, colors = gtSwitchColors(), onCheckedChange = { on ->
                    if (on) launcher.launch(perms) else { c.session.monitoringWanted = false; MonitoringService.stop(ctx) }
                }) },
            ) {
                Text(
                    if (state.running) "Listening for screams and glass breaking, and watching for abnormal stops in high-risk zones. Audio never leaves this phone."
                    else "Off — only the SOS button works. Turn on to detect distress automatically.",
                    style = MaterialTheme.typography.bodyMedium, color = g.textSecondary,
                )
                hint?.let { Text(it, color = g.danger, style = MaterialTheme.typography.bodyMedium) }
            }

            // ---- map + geofence ----
            val zoneName = state.inZone ?: state.zoneName
            GtCard(
                "📍 Live tracking & geofence",
                badge = { if (zoneName != null) Badge("⚠️ High-risk zone", Tone.BAD) else Badge("🌿 Safe zone", Tone.GOOD) },
            ) {
                LiveMap(state.lat, state.lon, c.zones.all(), zoneName != null)
                Text(
                    when {
                        state.lat == null -> "📡 Waiting for a location fix…"
                        state.inZone != null && state.stillCount > 0 -> "🚨 Not moved for ${state.stillCount} min inside \"${state.inZone}\" (alert at 20 min)"
                        state.inZone != null -> "⚠️ Inside \"${state.inZone}\" — detection is more sensitive here"
                        else -> "🚶 Normal movement · ${state.zonesCached} high-risk zones cached for offline use"
                    },
                    style = MaterialTheme.typography.bodySmall, color = g.textSecondary,
                )
            }

            // ---- edge AI ----
            GtCard("🧠 Edge-AI monitoring", badge = { Badge(if (state.audioActive) "TFLite running" else "TFLite idle") }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("🔊 Audio classification: ", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        when {
                            !state.running -> "—"
                            !state.audioActive -> state.audioProblem ?: "starting…"
                            state.lastLabel != null && state.lastDistress >= 0.5f -> "⚠️ ${state.lastLabel!!.lowercase().replace('_', ' ')}"
                            else -> "Ambient / normal"
                        },
                        fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium,
                    )
                }
                LinearProgressIndicator(
                    progress = { if (state.audioActive) state.lastDistress.coerceIn(0f, 1f) else 0f },
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(10.dp)),
                    color = if (state.lastDistress >= state.threshold) g.danger else g.primary,
                    trackColor = g.border,
                )
                Text(
                    "Distress ${"%.2f".format(state.lastDistress)} · alarm at ${"%.2f".format(state.threshold)} (lower when risk is high)" +
                        if (state.lastInferenceMs > 0) " · ${state.lastInferenceMs} ms" else "",
                    style = MaterialTheme.typography.bodySmall, color = g.textSecondary,
                )
                InfoRow(
                    "⚠️ Behaviour anomaly",
                    when {
                        !state.gpsActive -> "GPS off"
                        state.inZone != null && state.stillCount > 0 -> "Stopped ${state.stillCount} min"
                        else -> "None detected"
                    },
                    when {
                        !state.gpsActive -> Tone.NEUTRAL
                        state.inZone != null && state.stillCount > 0 -> Tone.WARN
                        else -> Tone.GOOD
                    },
                )
            }

            // ---- SOS + multi-tier relay ----
            val latest = history.firstOrNull()
            val active = latest?.takeIf { it.status == Outbox.PENDING }
            GtCard(
                "🆘 SOS & multi-tier relay",
                badge = {
                    when {
                        active != null -> Badge("🚨 SOS ACTIVE", Tone.BAD)
                        latest?.status == Outbox.SENT -> Badge("✅ Delivered", Tone.GOOD)
                        else -> Badge("Standby")
                    }
                },
            ) {
                TierRows(active, link, state)
                SosButton(onHold = { c.sosManager.sendNow() }, onTap = { sosHint = "Press and HOLD the button to send an SOS" })
                sosHint?.let { Text(it, color = g.danger, style = MaterialTheme.typography.bodySmall) }
                OutlinedButton(
                    onClick = { ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:112"))) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("📞 Call 112 (emergency services)") }
                Text(
                    latest?.let { lastSosText(it) } ?: "No SOS sent yet",
                    style = MaterialTheme.typography.bodySmall, color = g.textSecondary,
                )
                if (latest != null && (latest.status == Outbox.SENT || latest.status == Outbox.PENDING)) {
                    TextButton(onClick = { c.sosManager.markSafe(latest.payload.sosId, c.api) }) { Text("✋ I'm safe — cancel this SOS") }
                }
            }

            if (history.size > 1) {
                GtCard("🕘 Earlier SOS") {
                    history.drop(1).take(4).forEach { e ->
                        Text(lastSosText(e), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

private fun lastSosText(e: Outbox.Entry): String {
    val at = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(e.payload.createdAt * 1000))
    val what = e.payload.trigger.lowercase().replace('_', ' ')
    val status = when (e.status) {
        Outbox.PENDING -> when {
            e.smsSentAt != null -> "sent by SMS at ${time(e.smsSentAt)}, waiting for confirmation"
            e.meshAcked -> "a nearby phone delivered it (mesh)"
            e.meshAt != null -> "being relayed by nearby phones"
            else -> "waiting for network (${e.attempts} tries)"
        }
        Outbox.SENT -> "✅ delivered via ${e.sentVia?.lowercase() ?: "internet"}"
        Outbox.CANCELLED -> "cancelled — you marked yourself safe"
        else -> "rejected by server: ${e.lastError}"
    }
    return "⚠️ $what at $at — $status"
}

/** Live status of the three tiers: for the active SOS if there is one, otherwise what is available now. */
@Composable
private fun TierRows(active: Outbox.Entry?, link: Link, s: MonitorState) {
    val g = LocalGt.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(g.bg).padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        if (active == null) {
            InfoRow("🌐 Level 1 (Internet)", if (link.internet) "✅ Active" else "❌ Offline", if (link.internet) Tone.GOOD else Tone.BAD)
            InfoRow("📱 Level 2 (SMS fallback)", if (link.sms) "⚡ Standby" else "❌ No SIM / SMS", if (link.sms) Tone.NEUTRAL else Tone.BAD)
            InfoRow(
                "🕸️ Level 3 (Mesh + A*)",
                when { !s.meshActive -> "Off"; s.meshNeighbours > 0 -> "🔗 ${s.meshNeighbours} nearby"; else -> "🔍 Scanning" },
                when { !s.meshActive -> Tone.NEUTRAL; s.meshNeighbours > 0 -> Tone.GOOD; else -> Tone.NEUTRAL },
            )
        } else {
            val failed = active.attempts > 0 && active.lastError != null
            InfoRow(
                "🌐 Level 1 (Internet)",
                if (failed) "❌ Failed (${active.attempts}×)" else "⏳ Sending",
                if (failed) Tone.BAD else Tone.WARN,
            )
            InfoRow(
                "📱 Level 2 (SMS fallback)",
                active.smsSentAt?.let { "📱 SMS sent ${time(it)}" } ?: if (link.sms) "⚡ Standby" else "❌ Unavailable",
                when { active.smsSentAt != null -> Tone.GOOD; link.sms -> Tone.NEUTRAL; else -> Tone.BAD },
            )
            InfoRow(
                "🕸️ Level 3 (Mesh + A*)",
                when { active.meshAcked -> "✅ Delivered by relay"; active.meshAt != null -> "🕸️ Relaying"; else -> "Standby" },
                when { active.meshAcked -> Tone.GOOD; active.meshAt != null -> Tone.WARN; else -> Tone.NEUTRAL },
            )
        }
    }
}

/** Wide SOS button like the prototype, but press-and-hold so a pocket tap cannot send an alert. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SosButton(onHold: () -> Unit, onTap: () -> Unit) {
    val g = LocalGt.current
    val shape = RoundedCornerShape(60.dp)
    Box(
        Modifier.fillMaxWidth().height(64.dp).shadow(6.dp, shape, spotColor = g.sos).clip(shape).background(g.sos)
            .combinedClickable(onClick = onTap, onLongClick = onHold)
            .semantics { contentDescription = "Emergency SOS. Press and hold to send." },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("🚨 EMERGENCY SOS", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
            Text("press and hold", color = Color.White.copy(alpha = 0.9f), fontSize = 11.sp)
        }
    }
}
