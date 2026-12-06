package com.guardiantour.app

import com.guardiantour.app.data.ApiException
import com.guardiantour.app.data.SosPayload
import com.guardiantour.app.protocol.SignedFields
import com.guardiantour.app.protocol.SosCodec
import com.guardiantour.app.protocol.Trigger
import com.guardiantour.app.sos.CommunicationController
import com.guardiantour.app.sos.Outbox
import com.guardiantour.app.sos.SmsPacer
import com.guardiantour.app.sos.SmsResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.UUID

class CommunicationControllerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val key = ByteArray(32) { it.toByte() }
    private lateinit var outbox: Outbox
    private var online = true
    private var now = 1_000_000L
    private var gateway: String? = "+919900000000"
    private val internetCalls = mutableListOf<SosPayload>()
    private var internetResult: () -> Pair<String, Boolean> = { "ev1" to false }
    private val smsSent = mutableListOf<Pair<String, String>>()
    private var smsResult = SmsResult.OK
    private val meshed = mutableListOf<String>()
    private val confirmed = mutableListOf<String>()

    private fun controller(pacer: SmsPacer = SmsPacer(minGapMs = 0)) = CommunicationController(
        outbox,
        internet = { p -> internetCalls += p; internetResult() },
        sms = { to, body -> smsSent += to to body; smsResult },
        hasInternet = { online },
        gatewayNumber = { gateway },
        pacer = pacer,
        clock = { now },
        mesh = { p -> meshed += p.sosId },
        onConfirmed = { id -> confirmed += id },
    )

    @Before fun setUp() { outbox = Outbox(tmp.root) }

    private fun queue(): SosPayload {
        val f = SignedFields(UUID.randomUUID(), "65f1a2b3c4d5e6f708192a3b", 12.93456, 77.69123, 8, Trigger.SCREAM, 91, 62, 1765000000)
        val p = SosPayload(sosId = f.sosId.toString(), userId = f.userId, lat = f.lat, lon = f.lon, accuracyM = 8, trigger = "SCREAM",
            confidence = 91, risk = 62, createdAt = f.createdAt, sig = SosCodec.sign(f, key))
        outbox.put(Outbox.Entry(p))
        return p
    }

    @Test fun internetFirstNoSms() = runTest {
        val p = queue()
        val s = controller().deliverPending()
        assertEquals(1, s.delivered)
        assertTrue(smsSent.isEmpty())
        assertEquals(Outbox.SENT, outbox.get(p.sosId)!!.status)
        assertEquals("INTERNET", outbox.get(p.sosId)!!.sentVia)
    }

    @Test fun noInternetFallsBackToSmsWithValidSignedBody() = runTest {
        online = false
        val p = queue()
        val s = controller().deliverPending()
        assertEquals(1, s.viaSms)
        assertTrue(internetCalls.isEmpty())
        val (to, body) = smsSent.single()
        assertEquals("+919900000000", to)
        val (fields, sig) = SosCodec.parseSms(body) // the server will parse exactly this
        assertEquals(SosCodec.sign(fields, key), sig)
        assertTrue(body.length <= 160)
        val e = outbox.get(p.sosId)!!
        assertEquals(Outbox.PENDING, e.status) // still waiting for internet confirmation
        assertEquals(now, e.smsSentAt)
    }

    @Test fun internetFailureFallsBackToSms() = runTest {
        internetResult = { throw IOException("timeout") }
        queue()
        assertEquals(1, controller().deliverPending().viaSms)
        assertEquals(1, internetCalls.size)
    }

    @Test fun smsNotRepeatedTooSoonAndCapped() = runTest {
        online = false
        val p = queue()
        val c = controller()
        c.deliverPending(); c.deliverPending()
        assertEquals(1, smsSent.size)               // not re-sent immediately
        now += 15 * 60_000; c.deliverPending()
        assertEquals(2, smsSent.size)               // re-sent after 15 min
        now += 15 * 60_000; c.deliverPending()
        now += 15 * 60_000; c.deliverPending()
        assertEquals(3, smsSent.size)               // capped at 3 copies
        assertEquals(3, outbox.get(p.sosId)!!.smsCount)
    }

    @Test fun internetLaterConfirmsSmsDelivery() = runTest {
        online = false
        val p = queue()
        val c = controller()
        c.deliverPending()
        online = true; internetResult = { "ev9" to true } // server already had it from the SMS
        c.deliverPending()
        val e = outbox.get(p.sosId)!!
        assertEquals(Outbox.SENT, e.status)
        assertEquals("SMS", e.sentVia)
        assertEquals("ev9", e.eventId)
    }

    @Test fun noServiceKeepsPendingWithReason() = runTest {
        online = false; smsResult = SmsResult.NO_SERVICE
        val p = queue()
        controller().deliverPending()
        val e = outbox.get(p.sosId)!!
        assertEquals(Outbox.PENDING, e.status)
        assertNull(e.smsSentAt)
        assertEquals("SMS: no service", e.lastError)
    }

    @Test fun noGatewayNumber() = runTest {
        online = false; gateway = null
        val p = queue()
        controller().deliverPending()
        assertTrue(smsSent.isEmpty())
        assertEquals("no SMS gateway number configured", outbox.get(p.sosId)!!.lastError)
    }

    @Test fun rejectedSignatureIsFinalNoSms() = runTest {
        internetResult = { throw ApiException(401, "Invalid SOS signature") }
        val p = queue()
        controller().deliverPending()
        assertEquals(Outbox.REJECTED, outbox.get(p.sosId)!!.status)
        assertTrue(smsSent.isEmpty())
    }

    @Test fun serverErrorFallsBackToSms() = runTest {
        internetResult = { throw ApiException(503, "down") }
        queue()
        assertEquals(1, controller().deliverPending().viaSms)
    }

    @Test fun pacerLimitsBurst() = runTest {
        online = false
        repeat(5) { queue() }
        val s = controller(SmsPacer(minGapMs = 5_000)).deliverPending()
        assertEquals(1, s.viaSms) // all at the same instant: only one gets through
        assertEquals(4, s.stillPending - 1)
    }

    @Test fun pacerWindow() {
        val p = SmsPacer(minGapMs = 0, maxPerWindow = 3, windowMs = 1000)
        assertTrue(p.tryAcquire(0)); assertTrue(p.tryAcquire(1)); assertTrue(p.tryAcquire(2))
        assertFalse(p.tryAcquire(3))
        assertTrue(p.tryAcquire(1000))
    }

    @Test fun tier3MeshOnlyWhenInternetAndSmsBothFail() = runTest {
        online = false
        val p = queue()
        controller().deliverPending() // SMS works -> no mesh (paper Eq. 9: strict priority)
        assertTrue(meshed.isEmpty())

        val q = queue()
        outbox.update(p.sosId) { it.copy(status = Outbox.SENT) } // isolate q
        smsResult = SmsResult.NO_SERVICE
        val s = controller().deliverPending()
        assertEquals(listOf(q.sosId), meshed)
        assertEquals(1, s.viaMesh)
        assertEquals("MESH", outbox.get(q.sosId)!!.sentVia)
        assertEquals(Outbox.PENDING, outbox.get(q.sosId)!!.status) // still waits for a server confirmation
    }

    @Test fun noGatewayNumberGoesStraightToMesh() = runTest {
        online = false; gateway = null
        val p = queue()
        controller().deliverPending()
        assertEquals(listOf(p.sosId), meshed)
        assertTrue(smsSent.isEmpty())
    }

    @Test fun internetConfirmationAfterMeshIsReportedAsMeshAndStopsRelays() = runTest {
        online = false; gateway = null
        val p = queue()
        controller().deliverPending()
        online = true
        internetResult = { "ev9" to true } // a relay got there first
        controller().deliverPending()
        val e = outbox.get(p.sosId)!!
        assertEquals(Outbox.SENT, e.status)
        assertEquals("MESH", e.sentVia)
        assertEquals(listOf(p.sosId), confirmed)
    }
}
