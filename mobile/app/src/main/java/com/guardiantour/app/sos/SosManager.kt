package com.guardiantour.app.sos

import com.guardiantour.app.eval.FieldLog
import android.content.Context
import android.os.BatteryManager
import com.guardiantour.app.data.SosPayload
import com.guardiantour.app.data.Session
import com.guardiantour.app.location.LocationProvider
import com.guardiantour.app.protocol.SignedFields
import com.guardiantour.app.protocol.SosCodec
import com.guardiantour.app.protocol.Trigger
import com.guardiantour.app.service.Notifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Turns a detection (or the SOS button) into a delivered SOS:
 *   countdown (user can cancel a false alarm) -> location -> sign -> outbox -> send.
 */
class SosManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val session: Session,
    private val location: LocationProvider,
    private val outbox: Outbox,
    private val comms: CommunicationController,
) {
    data class Pending(val trigger: Trigger, val confidence: Int?, val secondsLeft: Int)

    private val _pending = MutableStateFlow<Pending?>(null)
    val pending: StateFlow<Pending?> = _pending.asStateFlow()
    private val _history = MutableStateFlow(outbox.all())
    val history: StateFlow<List<Outbox.Entry>> = _history.asStateFlow()
    private var countdown: Job? = null

    companion object {
        const val AUTO_COUNTDOWN_S = 10
        /** GPS stoppage is usually a rest break: give the user longer to cancel. */
        const val GPS_COUNTDOWN_S = 30
        /** Accuracy reported when no location at all is available. */
        const val UNKNOWN_ACCURACY_M = 1_000_000
    }

    /** Automatic detection: start a cancellable countdown. Ignored if one is already running. */
    @Synchronized
    fun raise(trigger: Trigger, confidence: Int?) {
        if (countdown?.isActive == true) return
        val seconds = if (trigger == Trigger.GPS_STOPPAGE) GPS_COUNTDOWN_S else AUTO_COUNTDOWN_S
        FieldLog.log("countdown_start", "trigger" to trigger.name, "confidence" to confidence, "seconds" to seconds)
        countdown = scope.launch {
            for (s in seconds downTo 1) {
                _pending.value = Pending(trigger, confidence, s)
                Notifications.showCountdown(context, trigger, s)
                delay(1000)
            }
            _pending.value = null
            Notifications.cancelCountdown(context)
            send(trigger, confidence)
        }
    }

    /** The user said they are fine. */
    @Synchronized
    fun cancelCountdown() {
        if (countdown?.isActive == true) FieldLog.log("countdown_cancelled", "trigger" to _pending.value?.trigger?.name)
        countdown?.cancel()
        countdown = null
        _pending.value = null
        Notifications.cancelCountdown(context)
    }

    /** SOS button (already confirmed by a long press): no countdown. */
    fun sendNow(trigger: Trigger = Trigger.MANUAL) {
        cancelCountdown()
        scope.launch { send(trigger, null) }
    }

    private suspend fun send(trigger: Trigger, confidence: Int?) {
        val user = session.user.value ?: return
        val key = session.deviceKey ?: return
        val loc = location.current()
        val fields = SignedFields(
            sosId = UUID.randomUUID(),
            userId = user.id,
            lat = SosCodec.roundCoord(loc?.latitude ?: 0.0),
            lon = SosCodec.roundCoord(loc?.longitude ?: 0.0),
            accuracyM = loc?.accuracy?.toInt()?.coerceIn(0, UNKNOWN_ACCURACY_M) ?: UNKNOWN_ACCURACY_M,
            trigger = trigger,
            confidence = if (trigger.isAudio) confidence ?: 0 else null,
            risk = session.cachedRisk.coerceIn(0, 100),
            createdAt = System.currentTimeMillis() / 1000,
        )
        val payload = SosPayload(
            sosId = fields.sosId.toString(), userId = fields.userId, lat = fields.lat, lon = fields.lon,
            accuracyM = fields.accuracyM, trigger = trigger.name, confidence = fields.confidence, risk = fields.risk,
            createdAt = fields.createdAt, sig = SosCodec.sign(fields, key), batteryPct = battery(),
        )
        outbox.put(Outbox.Entry(payload))
        FieldLog.log("sos_created", "sos" to payload.sosId, "trigger" to trigger.name, "acc_m" to payload.accuracyM,
            "gps_fix" to (loc != null), "battery" to payload.batteryPct)
        refresh()
        Notifications.showSent(context, trigger)
        SendWorker.enqueue(context) // guaranteed internet retry, even after the app is killed
        comms.deliverPending()      // immediate attempt: internet, else SMS
        refresh()
    }

    /** "I'm safe" after an SOS was already sent. */
    fun markSafe(sosId: String, api: com.guardiantour.app.data.ApiClient) = scope.launch {
        runCatching { api.cancelSos(sosId) }
        outbox.update(sosId) { if (it.status == Outbox.PENDING || it.status == Outbox.SENT) it.copy(status = Outbox.CANCELLED) else it }
        refresh()
    }

    fun refresh() { _history.value = outbox.all() }

    private fun battery(): Int? = (context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager)
        ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
}
