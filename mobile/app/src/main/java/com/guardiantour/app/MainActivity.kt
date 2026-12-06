package com.guardiantour.app

import kotlinx.coroutines.launch
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.guardiantour.app.service.MonitorState
import com.guardiantour.app.service.MonitoringService
import com.guardiantour.app.ui.AuthScreen
import com.guardiantour.app.ui.ContactsScreen
import com.guardiantour.app.ui.CountdownOverlay
import com.guardiantour.app.ui.GuardianTheme
import com.guardiantour.app.ui.HomeScreen
import com.guardiantour.app.ui.OnboardingScreen
import com.guardiantour.app.ui.SettingsScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // the SOS countdown must be visible on the lock screen
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        val c = (application as GuardianApp).container
        if (c.session.gatewayMode) com.guardiantour.app.gateway.GatewayService.start(this)
        // finish relaying anything still held (store-and-forward survives restarts)
        c.scope.launch { if (c.mesh.stats().waiting > 0) com.guardiantour.app.mesh.MeshService.start(this@MainActivity) }
        setContent {
            GuardianTheme {
                val user by c.session.user.collectAsState()
                val pending by c.sosManager.pending.collectAsState()
                val monitor by MonitorState.flow.collectAsState()
                var onboarded by remember { mutableStateOf(c.session.onboarded) }
                val nav = rememberNavController()

                // Resume monitoring when the app is opened (Android only allows starting it from the foreground).
                LaunchedEffect(user) {
                    if (user != null && c.session.monitoringWanted && !monitor.running) MonitoringService.start(this@MainActivity)
                    if (user != null) c.refreshRisk()
                }

                Scaffold { pad ->
                    val m = Modifier.fillMaxSize().padding(pad)
                    when {
                        pending != null -> CountdownOverlay(pending!!, onCancel = c.sosManager::cancelCountdown,
                            onSendNow = { c.sosManager.sendNow(pending!!.trigger) })
                        !onboarded -> OnboardingScreen { c.session.onboarded = true; onboarded = true }
                        else -> NavHost(nav, startDestination = if (user == null) "auth" else "home", modifier = m) {
                            composable("auth") { if (user != null) LaunchedEffect(Unit) { nav.navigate("home") { popUpTo(0) } }
                                AuthScreen(c, onServerSettings = { nav.navigate("settings") }) }
                            composable("home") {
                                if (user == null) LaunchedEffect(Unit) { nav.navigate("auth") { popUpTo(0) } }
                                HomeScreen(c, onContacts = { nav.navigate("contacts") }, onSettings = { nav.navigate("settings") })
                            }
                            composable("contacts") { ContactsScreen(c) }
                            composable("settings") { SettingsScreen(c, onDone = { nav.popBackStack() }) }
                        }
                    }
                }
            }
        }
    }
}
