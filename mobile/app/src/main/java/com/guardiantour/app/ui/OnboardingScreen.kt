package com.guardiantour.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun OnboardingScreen(onAccept: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("GuardianTour", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        Text("Automatic SOS for travellers, even without network coverage.", style = MaterialTheme.typography.titleMedium)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("What it does", fontWeight = FontWeight.Bold)
                Text("• Listens for screams and breaking glass and raises an SOS automatically.")
                Text("• Sends your location over the internet, and (soon) SMS or nearby phones when there is no internet.")
                Text("• Gives you 10 seconds to cancel before an automatic SOS is sent.")
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Your privacy", fontWeight = FontWeight.Bold)
                Text("• Audio is analysed on this phone only. It is never recorded to storage or uploaded.")
                Text("• Your location is sent only inside an SOS and for the local risk score.")
                Text("• Your phone number and emergency contacts are stored on the GuardianTour server to deliver alerts.")
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Important", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                Text("GuardianTour supports, but does not replace, official emergency services. Detection can miss events or raise false alarms. In an emergency in India, call 112.")
            }
        }
        Button(onClick = onAccept, modifier = Modifier.fillMaxWidth()) { Text("I understand") }
    }
}
