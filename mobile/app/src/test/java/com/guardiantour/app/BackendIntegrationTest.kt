package com.guardiantour.app

import com.guardiantour.app.data.ApiClient
import com.guardiantour.app.data.ApiException
import com.guardiantour.app.data.LoginReq
import com.guardiantour.app.data.RegisterReq
import com.guardiantour.app.data.SosPayload
import com.guardiantour.app.protocol.SignedFields
import com.guardiantour.app.protocol.SosCodec
import com.guardiantour.app.protocol.Trigger
import com.guardiantour.app.sos.Outbox
import com.guardiantour.app.sos.SosSender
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
        assertTrue(SosSender(api, outbox).flushInternet())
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
}
