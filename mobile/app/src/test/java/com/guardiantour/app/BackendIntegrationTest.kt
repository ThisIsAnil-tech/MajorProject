package com.guardiantour.app

import com.guardiantour.app.data.ApiClient
import com.guardiantour.app.data.ApiException
import com.guardiantour.app.data.ContactDto
import com.guardiantour.app.data.LoginReq
import com.guardiantour.app.data.RegisterReq
import com.guardiantour.app.data.SosPayload
import com.guardiantour.app.protocol.SignedFields
import com.guardiantour.app.protocol.SosCodec
import com.guardiantour.app.protocol.Trigger
import com.guardiantour.app.sos.Outbox
import com.guardiantour.app.sos.CommunicationController
import com.guardiantour.app.sos.SmsResult
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * End-to-end against a REAL running backend: the Kotlin app's signing, payload and
 * HTTP code must be accepted by the Python server.
 * Runs only when GT_BACKEND_URL is set, e.g.:
 *   GT_BACKEND_URL=http://127.0.0.1:8000 ./gradlew testDebugUnitTest
 */
class BackendIntegrationTest {
    @get:Rule val tmp = TemporaryFolder()
    private val base = System.getenv("GT_BACKEND_URL")
    private val gatewayToken = System.getenv("GT_GATEWAY_TOKEN") ?: "dev-only-gateway-token"

    @Test fun fullSosFlowAgainstRealBackend() = runTest {
        assumeTrue("GT_BACKEND_URL not set", base != null)
        var token: String? = null
        val api = ApiClient(baseUrl = { base!! }, token = { token })

        // 1. register + device key (what Session.signIn does)
        val phone = "+9177" + (10000000..99999999).random()
        val reg = api.register(RegisterReq("Kotlin Tester", phone, "kotlin-pass-1"))
        token = reg.accessToken
        assertEquals(reg.user.id, api.login(LoginReq(phone, "kotlin-pass-1")).user.id)
        val key = Base64.getDecoder().decode(api.registerDevice("JVM test").deviceKey)

        // 2. build + sign exactly like SosManager does
        val f = SignedFields(UUID.randomUUID(), reg.user.id, SosCodec.roundCoord(12.9715987), SosCodec.roundCoord(77.5945627),
            12, Trigger.SCREAM, 93, 40, System.currentTimeMillis() / 1000)
        val payload = SosPayload(sosId = f.sosId.toString(), userId = f.userId, lat = f.lat, lon = f.lon, accuracyM = f.accuracyM,
            trigger = f.trigger.name, confidence = f.confidence, risk = f.risk, createdAt = f.createdAt, sig = SosCodec.sign(f, key),
            batteryPct = 64)

        // 3. deliver through the real outbox + sender, logged OUT (an expired login must not block an SOS)
        token = null
        val outbox = Outbox(tmp.root)
        outbox.put(Outbox.Entry(payload))
        val comms = CommunicationController(outbox, internet = { p -> api.sendSos(p).let { it.eventId to it.duplicate } },
            sms = { _, _ -> SmsResult.FAILED }, hasInternet = { true }, gatewayNumber = { null })
        assertEquals(0, comms.deliverPending().stillPending)
        val sent = outbox.get(payload.sosId)!!
        assertEquals(Outbox.SENT, sent.status)
        println("Internet tier accepted: event ${sent.eventId}")

        // 4. same SOS as SMS through the gateway webhook -> recognised as the same event
        val sms = SosCodec.toSms(f, key)
        val http = OkHttpClient()
        val smsReq = Request.Builder().url("$base/api/v1/sms/inbound").header("X-Gateway-Token", gatewayToken)
            .post("""{"from":"+919800000000","body":"$sms"}""".toRequestBody("application/json".toMediaType())).build()
        http.newCall(smsReq).execute().use { r ->
            val body = r.body.string()
            assertEquals(body, 200, r.code)
            assertTrue(body, body.contains("\"duplicate\":true") && body.contains(sent.eventId!!))
            println("SMS tier recognised the same SOS: $body")
        }

        // 5. a tampered SOS is refused
        val tampered = payload.copy(sosId = UUID.randomUUID().toString())
        val err = runCatching { api.sendSos(tampered) }.exceptionOrNull() as ApiException
        assertEquals(401, err.code)

        // 6. tourist marks themself safe
        token = reg.accessToken
        api.cancelSos(payload.sosId)
        assertEquals("CANCELLED", api.mySos().first { it.sosId == payload.sosId }.status)

        // 7. risk endpoint works for the app
        val risk = api.risk(12.97, 77.59)
        println("Risk at Bengaluru: ${risk.risk} components=${risk.components}")
        assertTrue(risk.risk in 0..100)
    }

    @Test fun smsTierThroughGatewayAgainstRealBackend() = runTest {
        assumeTrue("GT_BACKEND_URL not set", base != null)
        var token: String? = null
        val api = ApiClient(baseUrl = { base!! }, token = { token })
        val reg = api.register(RegisterReq("SMS Tester", "+9166" + (10000000..99999999).random(), "kotlin-pass-1"))
        token = reg.accessToken
        val key = Base64.getDecoder().decode(api.registerDevice("JVM sms").deviceKey)
        val gatewayNumber = api.config().smsGatewayNumber ?: "+919900000000"

        val f = SignedFields(UUID.randomUUID(), reg.user.id, 30.0869, 78.2676, 25, Trigger.GPS_STOPPAGE, null, 80,
            System.currentTimeMillis() / 1000)
        val payload = SosPayload(sosId = f.sosId.toString(), userId = f.userId, lat = f.lat, lon = f.lon, accuracyM = f.accuracyM,
            trigger = f.trigger.name, confidence = null, risk = f.risk, createdAt = f.createdAt, sig = SosCodec.sign(f, key))
        val outbox = Outbox(tmp.root).apply { put(Outbox.Entry(payload)) }

        // Tourist phone: no internet. The SMS "radio" is the gateway phone, which forwards to the server.
        var online = false
        val forwarded = mutableListOf<Int>()
        val comms = CommunicationController(
            outbox,
            internet = { p -> api.sendSos(p).let { it.eventId to it.duplicate } },
            sms = { to, body ->
                assertEquals(gatewayNumber, to)
                forwarded += api.forwardSms("+919811111111", body, gatewayToken) // what GatewayForwardWorker does
                SmsResult.OK
            },
            hasInternet = { online },
            gatewayNumber = { gatewayNumber },
        )
        assertEquals(1, comms.deliverPending().viaSms)
        assertEquals(listOf(200), forwarded)
        assertEquals(Outbox.PENDING, outbox.get(payload.sosId)!!.status) // phone cannot know yet

        val ev = api.mySos().first { it.sosId == payload.sosId }
        assertEquals("SMS", ev.firstTier)
        println("Gateway delivered SOS as SMS tier: event ${ev.id}, trigger ${ev.trigger}")

        // Internet comes back: the phone gets its confirmation; the server still has ONE event.
        online = true
        comms.deliverPending()
        val e = outbox.get(payload.sosId)!!
        assertEquals(Outbox.SENT, e.status)
        assertEquals("SMS", e.sentVia)
        assertEquals(ev.id, e.eventId)
        assertEquals(1, api.mySos().count { it.sosId == payload.sosId })
    }

    @Test fun contactSmsSentByGatewayAgainstRealBackend() = runTest {
        assumeTrue("GT_BACKEND_URL not set", base != null)
        var token: String? = null
        val api = ApiClient(baseUrl = { base!! }, token = { token })
        val reg = api.register(RegisterReq("Contact Tester", "+9155" + (10000000..99999999).random(), "kotlin-pass-1"))
        token = reg.accessToken
        val key = Base64.getDecoder().decode(api.registerDevice("JVM contact").deviceKey)
        val mum = "+9144" + (10000000..99999999).random()
        api.addContact(ContactDto(name = "Mum", phone = mum, relation = "mother"))

        val f = SignedFields(UUID.randomUUID(), reg.user.id, 12.9716, 77.5946, 10, Trigger.MANUAL, null, 30,
            System.currentTimeMillis() / 1000)
        api.sendSos(SosPayload(sosId = f.sosId.toString(), userId = f.userId, lat = f.lat, lon = f.lon, accuracyM = f.accuracyM,
            trigger = f.trigger.name, confidence = null, risk = f.risk, createdAt = f.createdAt, sig = SosCodec.sign(f, key)))

        // The gateway phone's loop, with the SIM replaced by a recorder.
        val texts = mutableMapOf<String, String>()
        val relay = com.guardiantour.app.gateway.OutboundRelay(
            fetch = { api.gatewayOutbound(gatewayToken) },
            report = { id, ok, err -> api.gatewayReport(id, ok, err, gatewayToken) },
            sms = { to, body -> texts[to] = body; SmsResult.OK },
            pacer = com.guardiantour.app.sos.SmsPacer(minGapMs = 0, maxPerWindow = 1000),
        )
        repeat(20) { if (mum !in texts) relay.runOnce() } // other tests may have queued messages too
        val text = texts[mum] ?: error("contact SMS never reached the gateway")
        println("Contact SMS: $text")
        assert(text.contains("SOS from Contact Tester")) { text }
        assert(text.contains("https://maps.google.com/?q=12.97160,77.59460")) { text }
        assertEquals(0, api.gatewayOutbound(gatewayToken).count { it.to == mum }) // reported as sent, not re-offered
    }

    @Test fun meshRelayUploadsToRealBackend() = runTest {
        assumeTrue("GT_BACKEND_URL not set", base != null)
        // Tourist A: in a valley, no internet, no SMS. Hiker B: no signal either. Ranger C: has internet.
        var tokenA: String? = null; var tokenC: String? = null
        val apiA = ApiClient(baseUrl = { base!! }, token = { tokenA })
        val apiC = ApiClient(baseUrl = { base!! }, token = { tokenC })
        val a = apiA.register(RegisterReq("Mesh Origin", "+9133" + (10000000..99999999).random(), "kotlin-pass-1"))
        tokenA = a.accessToken
        val key = Base64.getDecoder().decode(apiA.registerDevice("JVM mesh").deviceKey)
        val c = apiC.register(RegisterReq("Mesh Relay", "+9122" + (10000000..99999999).random(), "kotlin-pass-1"))
        tokenC = c.accessToken

        val sim = MeshSim(System.currentTimeMillis())
        sim.node("A"); sim.node("B")
        sim.node("C", internet = true, uplink = com.guardiantour.app.mesh.Uplink { p ->
            apiC.sendSos(p); com.guardiantour.app.mesh.UplinkResult.DELIVERED
        })
        sim.link("A", "B"); sim.link("B", "C")

        val f = SignedFields(UUID.randomUUID(), a.user.id, 30.7346, 79.0669, 15, Trigger.SCREAM, 88, 75,
            System.currentTimeMillis() / 1000)
        val payload = SosPayload(sosId = f.sosId.toString(), userId = f.userId, lat = f.lat, lon = f.lon, accuracyM = f.accuracyM,
            trigger = f.trigger.name, confidence = f.confidence, risk = f.risk, createdAt = f.createdAt, sig = SosCodec.sign(f, key))
        sim.nodes["A"]!!.router.originate(payload); sim.run()
        assertEquals(listOf(payload.sosId), sim.nodes["A"]!!.acked)

        val ev = apiA.mySos().first { it.sosId == payload.sosId }
        assertEquals("MESH", ev.firstTier)
        // full event: hop count and which account relayed it
        val raw = OkHttpClient().newCall(
            Request.Builder().url("$base/api/v1/sos/${ev.id}").header("Authorization", "Bearer $tokenA").build(),
        ).execute().use { it.body.string() }
        val json = ApiClient.json.parseToJsonElement(raw).jsonObject
        val d = json["deliveries"]!!.jsonArray.single().jsonObject
        assertEquals(2, d["hop_count"]!!.jsonPrimitive.int) // relays B and C
        assertEquals(c.user.id, d["relayed_by"]!!.jsonPrimitive.content)
        println("Mesh SOS ${ev.id}: tier MESH, 2 hops, uploaded by relay ${c.user.id}")
    }
}

