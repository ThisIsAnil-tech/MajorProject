package com.guardiantour.app.service

import com.guardiantour.app.eval.FieldLog
import com.guardiantour.app.eval.FieldTest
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
import com.guardiantour.app.detection.GpsAnalyzer
import com.guardiantour.app.protocol.Trigger
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import android.os.Looper
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps detection running with the screen off:
 * audio distress detection, GPS abnormal-stoppage detection, periodic risk/zone refresh
 * and a delivery loop that keeps retrying pending SOS (internet, then SMS).
 */
class MonitoringService : LifecycleService() {
    private val container by lazy { (application as GuardianApp).container }
    private var audio: AudioMonitor? = null
    private var classifier: DistressClassifier? = null
    private val engine = DecisionEngine()
    private var riskJob: Job? = null
    private var deliveryJob: Job? = null
    private val gps = GpsAnalyzer()
    private var locationCallback: LocationCallback? = null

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
        if (hasLoc) startGps() else MonitorState.flow.update { it.copy(gpsActive = false) }
        startRiskRefresh()
        startDeliveryLoop()
        startBatterySampling()
        FieldLog.log("monitoring_start", "audio" to hasMic, "gps" to hasLoc)
        if (container.session.meshRelay) com.guardiantour.app.mesh.MeshService.start(this)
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
        audio = AudioMonitor(c, onResult = { probs, ms, level, gated ->
            val w = c.toWindowResult(probs)
            val risk = container.session.cachedRisk
            MonitorState.flow.update {
                it.copy(lastDistress = w.distress, lastLabel = w.label?.name, lastInferenceMs = ms, threshold = DecisionEngine.threshold(risk))
            }
            FieldLog.log("inference", "ms" to ms, "p" to (Math.round(w.distress * 1000) / 1000.0), "label" to w.label?.name,
                "level_dbfs" to (Math.round(level * 10) / 10.0), "gated" to gated)
            engine.onWindow(w, risk, android.os.SystemClock.elapsedRealtime())?.let { d ->
                FieldLog.log("detection", "trigger" to d.trigger.name, "confidence" to d.confidence, "threshold" to DecisionEngine.threshold(risk))
                container.sosManager.raise(d.trigger, d.confidence)
            }
        }).also { it.start(lifecycleScope) }
        MonitorState.flow.update { it.copy(audioActive = true, audioProblem = null) }
    }

    @android.annotation.SuppressLint("MissingPermission") // checked in onStartCommand
    private fun startGps() {
        if (locationCallback != null) return
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, GPS_INTERVAL_MS)
            .setMinUpdateIntervalMillis(GPS_INTERVAL_MS / 2)
            .build()
        val cb = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val loc = result.lastLocation ?: return
                val zone = container.zones.zoneAt(loc.latitude, loc.longitude)
                val alert = gps.onFix(GpsAnalyzer.Fix(loc.latitude, loc.longitude, loc.accuracy), inHighRiskZone = zone != null)
                MonitorState.flow.update { it.copy(gpsActive = true, stillCount = gps.count, inZone = zone?.name, lastFixAccuracyM = loc.accuracy,
                    lat = loc.latitude, lon = loc.longitude) }
                if (alert) {
                    FieldLog.log("detection", "trigger" to "GPS_STOPPAGE", "zone" to zone?.name)
                    container.sosManager.raise(Trigger.GPS_STOPPAGE, null)
                }
            }
        }
        LocationServices.getFusedLocationProviderClient(this).requestLocationUpdates(req, cb, Looper.getMainLooper())
        locationCallback = cb
        MonitorState.flow.update { it.copy(gpsActive = true) }
    }

    private fun startDeliveryLoop() {
        if (deliveryJob?.isActive == true) return
        deliveryJob = lifecycleScope.launch {
            while (isActive) {
                delay(DELIVERY_RETRY_MS)
                if (container.outbox.pending().isNotEmpty()) {
                    container.comms.deliverPending()
                    container.sosManager.refresh()
                }
            }
        }
    }

    private var batteryJob: Job? = null
    private fun startBatterySampling() {
        if (batteryJob?.isActive == true) return
        batteryJob = lifecycleScope.launch {
            while (isActive) { FieldTest.sampleBattery(this@MonitoringService); delay(5 * 60_000L) }
        }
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
        audio?.stop(); classifier?.close(); riskJob?.cancel(); deliveryJob?.cancel(); batteryJob?.cancel()
        FieldLog.log("monitoring_stop")
        locationCallback?.let { LocationServices.getFusedLocationProviderClient(this).removeLocationUpdates(it) }
        MonitorState.flow.update { it.copy(running = false, audioActive = false, gpsActive = false) }
        super.onDestroy()
    }

    companion object {
        private const val ACTION_STOP = "stop"
        private const val RISK_REFRESH_MS = 15 * 60 * 1000L
        private const val GPS_INTERVAL_MS = 60_000L
        private const val DELIVERY_RETRY_MS = 60_000L

        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, MonitoringService::class.java))
        fun stop(ctx: Context) = ctx.startService(Intent(ctx, MonitoringService::class.java).setAction(ACTION_STOP))
    }
}
