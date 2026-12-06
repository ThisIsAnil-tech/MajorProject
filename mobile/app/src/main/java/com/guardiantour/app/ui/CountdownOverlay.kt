package com.guardiantour.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guardiantour.app.protocol.Trigger
import com.guardiantour.app.sos.SosManager

@Composable
fun CountdownOverlay(p: SosManager.Pending, onCancel: () -> Unit, onSendNow: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(SosRed).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
    ) {
        Text(
            when (p.trigger) {
                Trigger.SCREAM -> "Scream detected"
                Trigger.GLASS_BREAK -> "Glass breaking detected"
                Trigger.GPS_STOPPAGE -> "You have not moved for a long time"
                Trigger.MANUAL -> "SOS"
            },
            color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
        )
        Text("Sending SOS in", color = Color.White, fontSize = 20.sp)
        Text("${p.secondsLeft}", color = Color.White, fontSize = 96.sp, fontWeight = FontWeight.Bold)
        Button(
            onClick = onCancel,
            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = SosRed),
            modifier = Modifier.fillMaxWidth().height(72.dp),
        ) { Text("I'm OK — cancel", fontSize = 22.sp, fontWeight = FontWeight.Bold) }
        Button(onClick = onSendNow, modifier = Modifier.fillMaxWidth()) { Text("Send now") }
    }
}
