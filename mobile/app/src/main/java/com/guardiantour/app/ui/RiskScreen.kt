package com.guardiantour.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guardiantour.app.AppContainer
import com.guardiantour.app.detection.DecisionEngine
import com.guardiantour.app.service.MonitorState
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Paper Eq. (11): r = 0.25·hist + 0.40·weather + 0.35·news, weights renormalised over available parts. */
private val PARTS = listOf(
    Triple("weather", "🌦️ Weather", 0.40),
    Triple("news", "📰 News reports", 0.35),
    Triple("hist", "🗂️ Past incidents", 0.25),
)

@Composable
fun RiskScreen(c: AppContainer) {
    val g = LocalGt.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by MonitorState.flow.collectAsState()
    val r by c.riskDetail.collectAsState()
    val at by c.riskDetailAt.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxWidth().background(g.bg)) {
        AppHeader(state.risk, state.riskUpdatedAt > 0)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            // ---- score ----
            val risk = r?.risk ?: state.risk
            val (level, tone) = riskLevel(risk)
            val (bg, fg) = toneColors(tone)
            GtCard("⚡ Dynamic risk score", badge = { Badge(if (r == null) "cached" else "live") }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("$risk", fontSize = 48.sp, fontWeight = FontWeight.ExtraBold, color = fg)
                    Text(" / 100", fontSize = 18.sp, color = g.textSecondary, modifier = Modifier.padding(top = 18.dp))
                    Box(Modifier.weight(1f))
                    Text(level, color = fg, fontWeight = FontWeight.Bold,
                        modifier = Modifier.clip(RoundedCornerShape(30.dp)).background(bg).padding(horizontal = 12.dp, vertical = 6.dp))
                }
                (r?.zone?.name ?: state.zoneName)?.let {
                    InfoRow("📍 High-risk zone", it, Tone.BAD)
                    Text("Inside this zone the score never drops below ${r?.zone?.minRisk ?: 60}.",
                        style = MaterialTheme.typography.bodySmall, color = g.textSecondary)
                }
                InfoRow("🎚️ Detection threshold θ", "%.2f".format(DecisionEngine.threshold(risk)))
                Text("Higher risk → lower θ → the audio detector reacts sooner (θ = 0.75 − 0.40·risk/100).",
                    style = MaterialTheme.typography.bodySmall, color = g.textSecondary)
            }

            // ---- components ----
            GtCard("🧮 What makes up the score") {
                if (r == null) Text("Tap Refresh when online to see the breakdown.", color = g.textSecondary)
                PARTS.forEach { (key, label, paperWeight) ->
                    val value = r?.components?.get(key)
                    val w = r?.weightsUsed?.get(key)
                    ComponentBar(label, value, w ?: paperWeight, available = r != null && value != null)
                }
                Text("Weights from the paper (40 / 35 / 25 %). Parts that are not available are left out and the rest re-weighted.",
                    style = MaterialTheme.typography.bodySmall, color = g.textSecondary)
            }

            // ---- weather ----
            GtCard("🌦️ Weather now", badge = { Badge("Open-Meteo") }) {
                val w = r?.weather
                if (w == null) Text("Not available right now.", color = g.textSecondary)
                else {
                    w.windKmh?.let { InfoRow("💨 Wind", "%.0f km/h".format(it)) }
                    w.rainMm?.let { InfoRow("🌧️ Rain (last hour)", "%.1f mm".format(it)) }
                    w.visibilityM?.let { InfoRow("👁️ Visibility", if (it >= 1000) "%.1f km".format(it / 1000) else "%.0f m".format(it)) }
                }
            }

            // ---- news ----
            val n = r?.news
            GtCard("📰 Live news alerts", badge = { Badge("GDELT") }) {
                when {
                    n == null -> Text("Not available right now.", color = g.textSecondary)
                    n.status == "pending" -> Text("Checking news for ${n.place?.district ?: "this area"}… Refresh in a minute.", color = g.textSecondary)
                    else -> {
                        InfoRow("Area", listOfNotNull(n.place?.district, n.place?.state).joinToString(", "))
                        InfoRow(
                            "Hazard reports (last ${n.windowHours ?: 72} h)", "${n.articles ?: 0}",
                            if ((n.articles ?: 0) == 0) Tone.GOOD else Tone.WARN,
                        )
                        if (n.headlines.isEmpty()) Text("✅ No recent reports of landslides, floods, accidents or crime here.",
                            style = MaterialTheme.typography.bodySmall, color = g.textSecondary)
                        n.headlines.forEach { h ->
                            Text(
                                "• ${h.title ?: h.url}" + (h.domain?.let { " ($it)" } ?: ""),
                                style = MaterialTheme.typography.bodySmall, color = g.primary,
                                textDecoration = TextDecoration.Underline,
                                modifier = Modifier.clickable(enabled = h.url != null) {
                                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(h.url)))
                                }.padding(vertical = 2.dp),
                            )
                        }
                        Text("Counts news articles that mention hazards in this district. It shows how much is being reported, not confirmed danger.",
                            style = MaterialTheme.typography.bodySmall, color = g.textSecondary)
                    }
                }
            }

            Button(
                onClick = {
                    busy = true; error = null
                    scope.launch {
                        c.refreshRisk()
                        if (c.riskDetailAt.value == at) error = "Could not reach the server — showing the last saved score."
                        busy = false
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (busy) "Refreshing…" else "🔄 Refresh risk context") }
            error?.let { Text(it, color = g.danger, style = MaterialTheme.typography.bodySmall) }
            val updated = if (at > 0) at else state.riskUpdatedAt
            if (updated > 0) Text("Updated ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(updated))}",
                style = MaterialTheme.typography.bodySmall, color = g.textSecondary)
        }
    }
}

@Composable
private fun ComponentBar(label: String, value: Int?, weight: Double, available: Boolean) {
    val g = LocalGt.current
    Column(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
            contentDescription = if (available) "$label $value out of 100, weight ${(weight * 100).toInt()} percent" else "$label not available"
        },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(if (available) "$value" else "n/a", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
            Text("  ·  ${(weight * 100).toInt()} %", color = g.textSecondary, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 2.dp))
        }
        Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(g.border)) {
            if (available && value != null && value > 0) {
                Box(Modifier.fillMaxWidth(value / 100f).fillMaxHeight().clip(RoundedCornerShape(4.dp)).background(g.primary))
            }
        }
    }
}
