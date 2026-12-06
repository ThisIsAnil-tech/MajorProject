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
import androidx.compose.material3.Text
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
import com.guardiantour.app.service.MonitoringService

@SuppressLint("BatteryLife")
@Composable
fun SettingsScreen(c: AppContainer, onDone: () -> Unit) {
    val ctx = LocalContext.current
    var url by remember { mutableStateOf(c.session.serverUrl) }
    val pm = ctx.getSystemService(PowerManager::class.java)
    val user by c.session.user.collectAsState()
    val loggedIn = user != null

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Settings", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(url, { url = it }, label = { Text("Server URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Button(onClick = { c.session.serverUrl = url; onDone() }, modifier = Modifier.fillMaxWidth()) { Text("Save server") }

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
                MonitoringService.stop(ctx); c.session.signOut(); onDone()
            }, modifier = Modifier.fillMaxWidth()) { Text("Log out") }
        }
    }
}
