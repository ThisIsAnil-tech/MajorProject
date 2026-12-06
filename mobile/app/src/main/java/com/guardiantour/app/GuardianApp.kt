package com.guardiantour.app

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.guardiantour.app.data.ApiClient
import com.guardiantour.app.data.SecureStore
import com.guardiantour.app.data.Session
import com.guardiantour.app.detection.DecisionEngine
import com.guardiantour.app.geo.ZoneRepository
import com.guardiantour.app.location.LocationProvider
import com.guardiantour.app.service.MonitorState
import com.guardiantour.app.service.Notifications
import com.guardiantour.app.sos.AndroidSmsTransport
import com.guardiantour.app.sos.CommunicationController
import com.guardiantour.app.sos.Outbox
import com.guardiantour.app.sos.SendWorker
import com.guardiantour.app.sos.SosManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.update

class AppContainer(private val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val secure = SecureStore(app)
    val session = Session(app, secure)
    val api = ApiClient(baseUrl = { session.serverUrl }, token = { session.token })
    /** Short timeouts for SOS delivery so a dead connection fails over to SMS quickly. */
    private val sosApi = ApiClient(baseUrl = { session.serverUrl }, token = { session.token }, timeoutSeconds = 6)
    val location = LocationProvider(app)
    val outbox = Outbox(app.filesDir)
    val zones = ZoneRepository(app.filesDir)
    val comms = CommunicationController(
        outbox,
        internet = { p -> sosApi.sendSos(p).let { it.eventId to it.duplicate } },
        sms = AndroidSmsTransport(app),
        hasInternet = ::hasInternet,
        gatewayNumber = { session.gatewayNumber },
    )
    val sosManager = SosManager(app, scope, session, location, outbox, comms)
    val gatewayQueue = com.guardiantour.app.gateway.GatewayQueue(app.filesDir)

    fun hasInternet(): Boolean {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** Refresh risk score, nearby high-risk zones and the SMS gateway number. Keeps cached values when offline. */
    suspend fun refreshRisk() {
        runCatching { api.config() }.onSuccess { cfg -> cfg.smsGatewayNumber?.let { if (session.gatewayNumber == null) session.gatewayNumber = it } }
        val loc = location.lastKnown() ?: location.current(5_000)
        if (loc != null) {
            runCatching { api.risk(loc.latitude, loc.longitude) }.onSuccess { r ->
                session.cachedRisk = r.risk
                session.cachedZoneName = r.zone?.name
            }
            val d = ZoneRepository.RADIUS_DEG
            runCatching { api.zones(loc.longitude - d, loc.latitude - d, loc.longitude + d, loc.latitude + d) }
                .onSuccess { zones.replace(it) }
        }
        MonitorState.flow.update {
            it.copy(risk = session.cachedRisk, zoneName = session.cachedZoneName, riskUpdatedAt = session.cachedRiskAt,
                threshold = DecisionEngine.threshold(session.cachedRisk), zonesCached = zones.all().size)
        }
    }
}

class GuardianApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Notifications.createChannels(this)
        if (container.outbox.pending().isNotEmpty()) SendWorker.enqueue(this) // finish anything left from last run
    }
}
