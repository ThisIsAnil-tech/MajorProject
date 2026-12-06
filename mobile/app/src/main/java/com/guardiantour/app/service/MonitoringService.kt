package com.guardiantour.app.service

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.guardiantour.app.GuardianApp
import com.guardiantour.app.audio.AudioMonitor
import com.guardiantour.app.audio.DistressClassifier
import com.guardiantour.app.detection.DecisionEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps detection running with the screen off:
 * audio distress detection + periodic risk refresh (adaptive threshold).
 * GPS anomaly detection is added in Phase 4.
 */
class MonitoringService : LifecycleService() {
    private val container by lazy { (application as GuardianApp).container }
    private var audio: AudioMonitor? = null
    private var classifier: DistressClassifier? = null
    private val engine = DecisionEngine()
    private var riskJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }

        val hasMic = granted(Manifest.permission.RECORD_AUDIO)
        val hasLoc = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        var types = 0
        if (hasMic) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (hasLoc) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        if (types == 0) { stopSelf(); return START_NOT_STICKY }
        try {
            ServiceCompat.startForeground(this, Notifications.ID_MONITOR, Notifications.monitoring(this, "Listening for distress"), types)
        } catch (e: Exception) {
            // Android refuses a microphone/location service started from the background.
            MonitorState.flow.update { it.copy(running = false, audioProblem = "Open the app to start monitoring") }
            stopSelf(); return START_NOT_STICKY
        }
        MonitorState.flow.update { it.copy(running = true) }
        if (hasMic) startAudio() else MonitorState.flow.update { it.copy(audioActive = false, audioProblem = "Microphone permission not granted") }
        startRiskRefresh()
        return START_STICKY
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun startAudio() {
        if (audio != null) return
        val (c, status) = DistressClassifier.load(this)
        if (c == null) {
            MonitorState.flow.update { it.copy(audioActive = false, audioProblem = (status as DistressClassifier.Status.Invalid).reason) }
            return
        }
        classifier = c
        audio = AudioMonitor(c, onResult = { probs, ms ->
            val w = c.toWindowResult(probs)
            val risk = container.session.cachedRisk
            MonitorState.flow.update {
                it.copy(lastDistress = w.distress, lastLabel = w.label?.name, lastInferenceMs = ms, threshold = DecisionEngine.threshold(risk))
            }
            engine.onWindow(w, risk, android.os.SystemClock.elapsedRealtime())?.let { d ->
                container.sosManager.raise(d.trigger, d.confidence)
            }
        }).also { it.start(lifecycleScope) }
        MonitorState.flow.update { it.copy(audioActive = true, audioProblem = null) }
    }

    private fun startRiskRefresh() {
        if (riskJob?.isActive == true) return
        riskJob = lifecycleScope.launch {
            while (isActive) {
                container.refreshRisk()
                delay(RISK_REFRESH_MS)
            }
        }
    }

    override fun onDestroy() {
        audio?.stop(); classifier?.close(); riskJob?.cancel()
        MonitorState.flow.update { it.copy(running = false, audioActive = false) }
        super.onDestroy()
    }

    companion object {
        private const val ACTION_STOP = "stop"
        private const val RISK_REFRESH_MS = 15 * 60 * 1000L

        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, MonitoringService::class.java))
        fun stop(ctx: Context) = ctx.startService(Intent(ctx, MonitoringService::class.java).setAction(ACTION_STOP))
    }
}
