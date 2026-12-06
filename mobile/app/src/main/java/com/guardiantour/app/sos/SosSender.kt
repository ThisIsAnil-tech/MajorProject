package com.guardiantour.app.sos

import android.util.Log
import com.guardiantour.app.data.ApiClient
import com.guardiantour.app.data.ApiException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Communication controller, Tier 1 (internet). Phase 4 adds the SMS tier and
 * Phase 6 the mesh tier behind the same outbox.
 */
class SosSender(private val api: ApiClient, private val outbox: Outbox) {
    private val lock = Mutex()

    /** Try to deliver all pending SOS. Returns true when nothing is left pending. */
    suspend fun flushInternet(): Boolean = lock.withLock {
        var allDone = true
        for (e in outbox.pending()) {
            val id = e.payload.sosId
            try {
                val res = api.sendSos(e.payload.copy(tier = "INTERNET", hopCount = 0))
                outbox.update(id) { it.copy(status = Outbox.SENT, sentVia = "INTERNET", eventId = res.eventId, attempts = it.attempts + 1, lastError = null) }
            } catch (ex: ApiException) {
                if (ex.code == 429 || ex.code >= 500) {
                    allDone = false
                    outbox.update(id) { it.copy(attempts = it.attempts + 1, lastError = ex.message) }
                } else {
                    // 401 bad signature / 422 invalid: retrying the same bytes cannot succeed
                    Log.e(TAG, "SOS $id rejected: ${ex.code} ${ex.message}")
                    outbox.update(id) { it.copy(status = Outbox.REJECTED, attempts = it.attempts + 1, lastError = "${ex.code}: ${ex.message}") }
                }
            } catch (ex: Exception) {
                allDone = false
                outbox.update(id) { it.copy(attempts = it.attempts + 1, lastError = ex.message ?: ex.javaClass.simpleName) }
            }
        }
        outbox.prune()
        allDone
    }

    companion object { private const val TAG = "SosSender" }
}
