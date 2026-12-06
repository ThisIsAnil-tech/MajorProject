package com.guardiantour.app.sos

import com.guardiantour.app.eval.FieldLog
import com.guardiantour.app.data.ApiException
import com.guardiantour.app.data.SosPayload
import com.guardiantour.app.protocol.SignedFields
import com.guardiantour.app.protocol.SosCodec
import com.guardiantour.app.protocol.Trigger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** Tier 1 transport. Returns the server's (eventId, duplicate). Throws ApiException / IOException. */
fun interface InternetTransport { suspend fun send(p: SosPayload): Pair<String, Boolean> }

enum class SmsResult { OK, NO_SERVICE, NO_PERMISSION, RATE_LIMITED, FAILED }

/** Tier 2 transport. */
fun interface SmsTransport { suspend fun send(to: String, body: String): SmsResult }

/**
 * Keeps SMS sending under Android's per-app limit. Android's default is 30 SMS per
 * 30 minutes; the paper saw 10 of 31 rapid sends held back by it. We stay well below.
 */
class SmsPacer(
    private val minGapMs: Long = 5_000,
    private val maxPerWindow: Int = 20,
    private val windowMs: Long = 30 * 60_000,
) {
    private val sent = ArrayDeque<Long>()

    @Synchronized fun tryAcquire(now: Long): Boolean {
        while (sent.isNotEmpty() && now - sent.first() >= windowMs) sent.removeFirst()
        if (sent.size >= maxPerWindow) return false
        if (sent.isNotEmpty() && now - sent.last() < minGapMs) return false
        sent.addLast(now)
        return true
    }
}

/**
 * Communication controller — paper Eq. (9):
 *   Tier 1 (internet) if available, else Tier 2 (SMS), else Tier 3 (mesh, Phase 6).
 * An SOS stays PENDING until the server confirms it over the internet. An SMS copy is
 * sent when the internet is down and re-sent at most [maxSms] times, [smsResendMs] apart.
 * The server de-duplicates by sos_id, so extra copies never create extra alerts.
 */
class CommunicationController(
    private val outbox: Outbox,
    private val internet: InternetTransport,
    private val sms: SmsTransport,
    private val hasInternet: () -> Boolean,
    private val gatewayNumber: () -> String?,
    private val pacer: SmsPacer = SmsPacer(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val smsResendMs: Long = 15 * 60_000,
    private val maxSms: Int = 3,
    /** Tier 3 hand-off (MeshRouter.originate); null when the mesh is not available. */
    private val mesh: (suspend (SosPayload) -> Unit)? = null,
    /** Told when the server confirmed an SOS, so mesh relays can stop carrying it. */
    private val onConfirmed: suspend (sosId: String) -> Unit = {},
) {
    private val lock = Mutex()

    data class Summary(val delivered: Int, val viaSms: Int, val stillPending: Int, val viaMesh: Int = 0)

    companion object {
        /** The SMS body is the signed canonical string + signature (docs/sos-protocol.md §4.2). */
        fun smsBody(p: SosPayload): String {
            val f = SignedFields(
                sosId = UUID.fromString(p.sosId), userId = p.userId, lat = p.lat, lon = p.lon, accuracyM = p.accuracyM,
                trigger = Trigger.valueOf(p.trigger), confidence = p.confidence, risk = p.risk, createdAt = p.createdAt,
            )
            return "${SosCodec.canonical(f)};${p.sig}"
        }
    }

    suspend fun deliverPending(): Summary = lock.withLock {
        var delivered = 0; var viaSms = 0; var viaMesh = 0
        for (e in outbox.pending()) {
            val id = e.payload.sosId
            if (tryInternet(e)) { delivered++; continue }
            if (trySms(outbox.get(id) ?: continue)) { viaSms++; continue }
            // Tier 3 (paper Eq. 9): no internet and no SMS copy has gone out -> mesh.
            val cur = outbox.get(id) ?: continue
            if (mesh != null && cur.smsSentAt == null) {
                if (cur.meshAt == null) FieldLog.log("mesh_handoff", "sos" to id)
                mesh.invoke(cur.payload) // idempotent: the router keeps one copy per sos_id
                if (cur.meshAt == null) {
                    outbox.update(id) { it.copy(meshAt = clock(), sentVia = "MESH") }
                    viaMesh++
                }
            }
        }
        outbox.prune()
        Summary(delivered, viaSms, outbox.pending().size, viaMesh)
    }

    /** Tier 1. Returns true when the entry is finished (delivered or permanently rejected). */
    private suspend fun tryInternet(e: Outbox.Entry): Boolean {
        val id = e.payload.sosId
        if (!hasInternet()) return false
        return try {
            val (eventId, duplicate) = internet.send(e.payload.copy(tier = "INTERNET", hopCount = 0))
            val via = when {
                duplicate && e.smsSentAt != null -> "SMS"
                duplicate && e.meshAt != null -> "MESH"
                else -> "INTERNET"
            }
            outbox.update(id) { it.copy(status = Outbox.SENT, sentVia = via, eventId = eventId, attempts = it.attempts + 1, lastError = null) }
            FieldLog.log("sos_confirmed", "sos" to id, "via" to via, "duplicate" to duplicate, "attempts" to e.attempts + 1)
            runCatching { onConfirmed(id) }
            true
        } catch (ex: ApiException) {
            if (ex.code == 429 || ex.code >= 500) {
                outbox.update(id) { it.copy(attempts = it.attempts + 1, lastError = "server ${ex.code}") }
                false
            } else {
                // 401 bad signature / 422 invalid: resending the same bytes cannot succeed
                outbox.update(id) { it.copy(status = Outbox.REJECTED, attempts = it.attempts + 1, lastError = "${ex.code}: ${ex.message}") }
                true
            }
        } catch (ex: Exception) {
            FieldLog.log("internet_failed", "sos" to id, "error" to (ex.message ?: ex.javaClass.simpleName))
            outbox.update(id) { it.copy(attempts = it.attempts + 1, lastError = "internet: ${ex.message ?: ex.javaClass.simpleName}") }
            false
        }
    }

    /** Tier 2. Returns true when an SMS copy was handed to the network now. */
    private suspend fun trySms(e: Outbox.Entry): Boolean {
        val id = e.payload.sosId
        val number = gatewayNumber()?.takeIf { it.isNotBlank() } ?: run {
            outbox.update(id) { it.copy(lastError = "no SMS gateway number configured") }
            return false
        }
        val now = clock()
        if (e.smsCount >= maxSms) return false
        if (e.smsSentAt != null && now - e.smsSentAt < smsResendMs) return false
        if (!pacer.tryAcquire(now)) {
            outbox.update(id) { it.copy(lastError = "SMS paced (Android send limit)") }
            return false
        }
        return when (val r = sms.send(number, smsBody(e.payload))) {
            SmsResult.OK -> {
                FieldLog.log("sms_sent", "sos" to id, "count" to e.smsCount + 1)
                outbox.update(id) { it.copy(smsSentAt = now, smsCount = it.smsCount + 1, sentVia = "SMS", lastError = null) }
                true
            }
            else -> {
                outbox.update(id) { it.copy(lastError = "SMS: ${r.name.lowercase().replace('_', ' ')}") }
                false
            }
        }
    }
}
