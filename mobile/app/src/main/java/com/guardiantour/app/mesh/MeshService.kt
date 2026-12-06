package com.guardiantour.app.mesh

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.guardiantour.app.GuardianApp
import com.guardiantour.app.R
import com.guardiantour.app.service.MonitorState
import com.guardiantour.app.service.Notifications
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps the mesh radio on: while monitoring runs with "Help nearby tourists" on, and
 * whenever this phone still holds an undelivered SOS (its own or one it is relaying).
 * Foreground type connectedDevice (Bluetooth / Wi-Fi peers).
 */
class MeshService : LifecycleService() {
    private var loop: Job? = null

    companion object {
        private const val ID = 11
        private const val TICK_MS = 10_000L
        fun start(ctx: Context) {
            if (!NearbyMesh.hasPermissions(ctx)) return
            // Android may refuse to start a foreground service from the background; the next
            // app open or monitoring start will try again, and SMS/internet keep working.
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, MeshService::class.java)) }
        }
    }

    private fun notification(text: String): Notification = NotificationCompat.Builder(this, Notifications.CH_MONITOR)
        .setSmallIcon(R.drawable.ic_shield)
        .setContentTitle("GuardianTour mesh")
        .setContentText(text)
        .setOngoing(true)
        .build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        try {
            ServiceCompat.startForeground(this, ID, notification("Looking for nearby phones"), type)
        } catch (e: Exception) {
            stopSelf(); return START_NOT_STICKY
        }
        if (loop?.isActive == true) return START_STICKY
        val c = (application as GuardianApp).container
        loop = lifecycleScope.launch {
            if (!c.nearby.start(c.mesh)) {
                MonitorState.flow.update { it.copy(meshActive = false, meshProblem = c.nearby.lastError) }
                stopSelf(); return@launch
            }
            while (isActive) {
                c.mesh.tick()
                val s = c.mesh.stats()
                val peers = c.mesh.peers()
                MonitorState.flow.update {
                    it.copy(meshActive = true, meshProblem = null, meshNeighbours = s.neighbours, meshWaiting = s.waiting,
                        meshRelayed = s.delivered, meshPeers = peers, meshMyHops = s.myHops, meshLastRelayAt = s.lastRelayAt)
                }
                val text = "${s.neighbours} phone${if (s.neighbours == 1) "" else "s"} nearby" +
                    if (s.waiting > 0) " · ${s.waiting} SOS waiting to be relayed" else ""
                getSystemService(android.app.NotificationManager::class.java).notify(ID, notification(text))
                val wanted = (c.session.meshRelay && MonitorState.flow.value.running) || s.waiting > 0
                if (!wanted) break
                delay(TICK_MS)
            }
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        loop?.cancel()
        (application as GuardianApp).container.nearby.stop()
        MonitorState.flow.update { it.copy(meshActive = false, meshNeighbours = 0, meshPeers = emptyList()) }
        super.onDestroy()
    }
}
