package com.guardiantour.app.gateway

import com.guardiantour.app.data.ApiException
import com.guardiantour.app.data.OutboundSmsDto
import com.guardiantour.app.sos.SmsPacer
import com.guardiantour.app.sos.SmsResult
import com.guardiantour.app.sos.SmsTransport

/**
 * Gateway mode, outbound: sends the server's emergency-contact SMS from this phone's SIM.
 * The server claims each message for 5 minutes; we report the result so failures are
 * retried (max 3 attempts) and the dashboard shows what was delivered.
 */
class OutboundRelay(
    private val fetch: suspend () -> List<OutboundSmsDto>,
    private val report: suspend (id: String, ok: Boolean, error: String?) -> Unit,
    private val sms: SmsTransport,
    private val pacer: SmsPacer = SmsPacer(minGapMs = 3_000, maxPerWindow = 25),
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) {
    sealed interface Outcome {
        data class Done(val sent: Int, val failed: Int) : Outcome
        data object BadToken : Outcome
        data class Offline(val reason: String) : Outcome
    }

    suspend fun runOnce(): Outcome {
        val batch = try {
            fetch()
        } catch (e: ApiException) {
            return if (e.code == 401) Outcome.BadToken else Outcome.Offline("HTTP ${e.code}")
        } catch (e: Exception) {
            return Outcome.Offline(e.message ?: "no network")
        }
        var sent = 0
        var failed = 0
        for (m in batch) {
            // Wait for the pacer instead of skipping: the message is already claimed for us.
            var waited = 0L
            while (!pacer.tryAcquire(clock())) {
                if (waited > 120_000) break
                sleep(1_000); waited += 1_000
            }
            val r = sms.send(m.to, m.body)
            val ok = r == SmsResult.OK
            if (ok) sent++ else failed++
            // If reporting fails the claim expires and the server offers it again: a contact may
            // then get a duplicate, which is safer than never getting the alert.
            runCatching { report(m.id, ok, if (ok) null else r.name.lowercase()) }
        }
        return Outcome.Done(sent, failed)
    }
}
