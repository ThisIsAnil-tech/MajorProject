package com.guardiantour.app

import android.app.Application
import com.guardiantour.app.data.ApiClient
import com.guardiantour.app.data.SecureStore
import com.guardiantour.app.data.Session
import com.guardiantour.app.location.LocationProvider
import com.guardiantour.app.service.MonitorState
import com.guardiantour.app.service.Notifications
import com.guardiantour.app.sos.Outbox
import com.guardiantour.app.sos.SendWorker
import com.guardiantour.app.sos.SosManager
import com.guardiantour.app.sos.SosSender
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.update

class AppContainer(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val secure = SecureStore(app)
    val session = Session(app, secure)
    val api = ApiClient(baseUrl = { session.serverUrl }, token = { session.token })
    val location = LocationProvider(app)
    val outbox = Outbox(app.filesDir)
    val sosSender = SosSender(api, outbox)
    val sosManager = SosManager(app, scope, session, location, outbox, sosSender)

    /** Fetch the risk score for the current location; keeps the cached value when offline. */
    suspend fun refreshRisk() {
        val loc = location.lastKnown() ?: location.current(5_000) ?: return
        runCatching { api.risk(loc.latitude, loc.longitude) }.onSuccess { r ->
            session.cachedRisk = r.risk
            session.cachedZoneName = r.zone?.name
        }
        MonitorState.flow.update {
            it.copy(risk = session.cachedRisk, zoneName = session.cachedZoneName, riskUpdatedAt = session.cachedRiskAt,
                threshold = com.guardiantour.app.detection.DecisionEngine.threshold(session.cachedRisk))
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
