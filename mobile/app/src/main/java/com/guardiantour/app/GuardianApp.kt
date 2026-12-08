package com.guardiantour.app

import com.guardiantour.app.data.ApiException
import com.guardiantour.app.data.SosPayload
import com.guardiantour.app.mesh.FileMeshStore
import com.guardiantour.app.mesh.MeshRouter
import com.guardiantour.app.mesh.MeshService
import com.guardiantour.app.mesh.NearbyMesh
import com.guardiantour.app.mesh.UplinkResult
import com.guardiantour.app.sos.SmsPacer
import com.guardiantour.app.sos.SmsResult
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
    private val smsTransport = AndroidSmsTransport(app)
    /** One pacer for every SMS this app sends (Android's limit is per app). */
    private val smsPacer = SmsPacer()

    val nearby = NearbyMesh(app, scope)
    val mesh = MeshRouter(
        link = nearby,
        uplink = ::meshUplink,
        hasConnectivity = ::hasInternet,
        store = FileMeshStore(app.filesDir),
        onAck = { id -> outbox.update(id) { it.copy(meshAcked = true) } },
        position = { MonitorState.flow.value.let { s -> if (s.lat != null && s.lon != null) s.lat to s.lon else null } },
    )
    val comms = CommunicationController(
        outbox,
        internet = { p -> sosApi.sendSos(p).let { it.eventId to it.duplicate } },
        sms = smsTransport,
        hasInternet = ::hasInternet,
        gatewayNumber = { session.gatewayNumber },
        pacer = smsPacer,
        mesh = { p -> mesh.originate(p); MeshService.start(app) },
        onConfirmed = { id -> mesh.confirmed(id) },
    )

    /** A relay's way out for someone else's SOS: internet first, else an SMS to the gateway. */
    private suspend fun meshUplink(p: SosPayload): UplinkResult {
        if (hasInternet()) {
            return try {
                sosApi.sendSos(p) // logged-in relays are recorded by the server as relayed_by
                UplinkResult.DELIVERED
            } catch (e: ApiException) {
                if (e.code == 401 || e.code == 422) UplinkResult.REJECTED else UplinkResult.FAILED
            } catch (e: Exception) {
                UplinkResult.FAILED
            }
        }
        val number = session.gatewayNumber ?: return UplinkResult.FAILED
        if (!smsPacer.tryAcquire(System.currentTimeMillis())) return UplinkResult.FAILED
        return if (smsTransport.send(number, CommunicationController.smsBody(p)) == SmsResult.OK) UplinkResult.SMS_SENT
        else UplinkResult.FAILED
    }
    val sosManager = SosManager(app, scope, session, location, outbox, comms)
    val gatewayQueue = com.guardiantour.app.gateway.GatewayQueue(app.filesDir)

    /** Latest full risk answer (components, weather, news) for the Risk screen; null until first fetched. */
    val riskDetail = kotlinx.coroutines.flow.MutableStateFlow<com.guardiantour.app.data.RiskDto?>(null)
    val riskDetailAt = kotlinx.coroutines.flow.MutableStateFlow(0L)

    /** Tier 2 is possible: SIM ready, not in airplane mode, SMS permission granted. Says nothing about signal strength. */
    fun smsReady(): Boolean {
        val tm = app.getSystemService(android.telephony.TelephonyManager::class.java) ?: return false
        val airplane = android.provider.Settings.Global.getInt(app.contentResolver, android.provider.Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        val perm = androidx.core.content.ContextCompat.checkSelfPermission(app, android.Manifest.permission.SEND_SMS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        return tm.simState == android.telephony.TelephonyManager.SIM_STATE_READY && !airplane && perm
    }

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
            MonitorState.flow.update { if (it.lat == null) it.copy(lat = loc.latitude, lon = loc.longitude) else it }
            runCatching { api.risk(loc.latitude, loc.longitude) }.onSuccess { r ->
                riskDetail.value = r
                riskDetailAt.value = System.currentTimeMillis()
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
        com.guardiantour.app.eval.FieldTest.init(this)
        container = AppContainer(this)
        Notifications.createChannels(this)
        if (container.outbox.pending().isNotEmpty()) SendWorker.enqueue(this) // finish anything left from last run
    }
}
