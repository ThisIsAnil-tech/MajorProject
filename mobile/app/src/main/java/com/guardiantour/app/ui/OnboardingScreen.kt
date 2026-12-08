package com.guardiantour.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guardiantour.app.sos.SosManager

@Composable
private fun Point(icon: String, text: String) {
    val g = LocalGt.current
    Row(verticalAlignment = Alignment.Top) {
        Text(icon, fontSize = 18.sp, modifier = Modifier.width(30.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = g.text, modifier = Modifier.weight(1f))
    }
}

@Composable
fun OnboardingScreen(onAccept: () -> Unit) {
    val g = LocalGt.current
    Column(
        Modifier.fillMaxSize().background(g.bg).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LogoTile(84.dp)
        Text(
            "GuardianTour",
            style = TextStyle(
                brush = Brush.linearGradient(listOf(Color(0xFF166B8F), Color(0xFF2B9BBE))),
                fontFamily = Inter, fontWeight = FontWeight.ExtraBold, fontSize = 28.sp,
            ),
        )
        Text(
            "Automatic SOS for travellers, even without network coverage.",
            style = MaterialTheme.typography.titleMedium, color = g.textSecondary, textAlign = TextAlign.Center,
        )

        GtCard("🛡️ What it does") {
            Point("🧠", "Listens for screams and breaking glass on the phone and raises an SOS automatically.")
            Point("📶", "Sends your location over the internet; without internet by SMS, or through nearby phones (mesh).")
            Point("⏱️", "Gives you ${SosManager.AUTO_COUNTDOWN_S} seconds to cancel before an automatic SOS is sent.")
        }
        GtCard("🔒 Your privacy") {
            Point("🎙️", "Audio is analysed on this phone only. It is never recorded to storage or uploaded.")
            Point("📍", "Your location is sent only inside an SOS and for the local risk score.")
            Point("🕸️", "If your phone relays another tourist's SOS, its approximate position (about 100 m) and the time are added to that SOS.")
            Point("👥", "Your phone number and emergency contacts are stored on the GuardianTour server to deliver alerts.")
        }
        GtCard("⚠️ Important", badge = { Badge("read this", Tone.BAD) }) {
            Text(
                "GuardianTour supports, but does not replace, official emergency services. Detection can miss events or raise " +
                    "false alarms. In an emergency in India, call 112.",
                style = MaterialTheme.typography.bodyMedium, color = g.text,
            )
        }
        Button(onClick = onAccept, modifier = Modifier.fillMaxWidth().height(50.dp)) { Text("I understand", fontSize = 16.sp) }
    }
}
