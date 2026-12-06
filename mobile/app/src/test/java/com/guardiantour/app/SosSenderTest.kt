package com.guardiantour.app

import com.guardiantour.app.data.ApiClient
import com.guardiantour.app.data.SosPayload
import com.guardiantour.app.sos.Outbox
import com.guardiantour.app.sos.SosSender
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

/** Delivery and retry rules of the internet tier, against a scripted HTTP server. */
class SosSenderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private lateinit var outbox: Outbox
    private lateinit var sender: SosSender

    @Before fun setUp() {
        server.start()
        outbox = Outbox(tmp.root)
        sender = SosSender(ApiClient(baseUrl = { server.url("/").toString() }, token = { null }, timeoutSeconds = 2), outbox)
    }

    @After fun tearDown() = server.close()

    private fun queue(): String {
        val id = UUID.randomUUID().toString()
        outbox.put(Outbox.Entry(SosPayload(sosId = id, userId = "0".repeat(24), lat = 1.0, lon = 2.0, accuracyM = 5,
            trigger = "MANUAL", confidence = null, risk = 0, createdAt = 1, sig = "A".repeat(16))))
        return id
    }

    private fun ok(id: String) = MockResponse.Builder().code(200)
        .body("""{"event_id":"e1","sos_id":"$id","duplicate":false,"status":"OPEN"}""").build()

    @Test fun deliveredMarksSent() = runTest {
        val id = queue()
        server.enqueue(ok(id))
        assertTrue(sender.flushInternet())
        val e = outbox.get(id)!!
        assertEquals(Outbox.SENT, e.status); assertEquals("INTERNET", e.sentVia); assertEquals("e1", e.eventId)
        val req = server.takeRequest()
        assertEquals("/api/v1/sos", req.url.encodedPath)
        assertFalse("SOS must not need a login", req.headers.names().contains("Authorization"))
    }

    @Test fun serverErrorKeepsPendingForRetry() = runTest {
        val id = queue()
        server.enqueue(MockResponse.Builder().code(503).build())
        assertFalse(sender.flushInternet())
        assertEquals(Outbox.PENDING, outbox.get(id)!!.status)
        assertEquals(1, outbox.get(id)!!.attempts)
        server.enqueue(ok(id))
        assertTrue(sender.flushInternet())
        assertEquals(Outbox.SENT, outbox.get(id)!!.status)
    }

    @Test fun rateLimitedKeepsPending() = runTest {
        val id = queue()
        server.enqueue(MockResponse.Builder().code(429).body("""{"detail":"Too many"}""").build())
        assertFalse(sender.flushInternet())
        assertEquals(Outbox.PENDING, outbox.get(id)!!.status)
    }

    @Test fun badSignatureIsNotRetriedForever() = runTest {
        val id = queue()
        server.enqueue(MockResponse.Builder().code(401).body("""{"detail":"Invalid SOS signature"}""").build())
        assertTrue(sender.flushInternet())
        val e = outbox.get(id)!!
        assertEquals(Outbox.REJECTED, e.status)
        assertEquals("401: Invalid SOS signature", e.lastError)
    }

    @Test fun networkDownKeepsPending() = runTest {
        val id = queue()
        server.close() // nothing listening
        assertFalse(sender.flushInternet())
        assertEquals(Outbox.PENDING, outbox.get(id)!!.status)
    }

    @Test fun outboxSurvivesRestart() {
        val id = queue()
        assertEquals(id, Outbox(tmp.root).pending().single().payload.sosId)
    }
}
