package com.guardiantour.app

import com.guardiantour.app.data.ApiClient
import com.guardiantour.app.data.SosPayload
import com.guardiantour.app.eval.FieldLog
import com.guardiantour.app.sos.CommunicationController
import com.guardiantour.app.sos.Outbox
import com.guardiantour.app.sos.SmsResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FieldLogTest {
    @get:Rule val tmp = TemporaryFolder()

    @After fun off() = FieldLog.disable()

    @Test fun offByDefaultAndWritesNothing() {
        FieldLog.log("anything", "x" to 1)
        assertTrue(!FieldLog.enabled)
    }

    @Test fun deliveryEventsHaveTheFormatTheReportScriptReads() = runTest {
        val log = tmp.newFile("fieldlog.jsonl")
        var mono = 5_000L
        FieldLog.enable(log) { mono }
        val outbox = Outbox(tmp.newFolder())
        val p = SosPayload(sosId = "11111111-1111-4111-8111-111111111111", userId = "65f1a2b3c4d5e6f708192a3b", lat = 1.0, lon = 2.0,
            accuracyM = 5, trigger = "MANUAL", confidence = null, risk = 10, createdAt = 1, sig = "AAAAAAAAAAAAAAAA")
        outbox.put(Outbox.Entry(p))
        var online = false
        val comms = CommunicationController(outbox, internet = { "ev" to true /* the SMS copy got there first */ }, sms = { _, _ -> SmsResult.OK },
            hasInternet = { online }, gatewayNumber = { "+919900000000" })
        comms.deliverPending() // SMS
        mono = 7_500L; online = true
        comms.deliverPending() // confirmed

        val lines = log.readLines().map { ApiClient.json.parseToJsonElement(it).jsonObject }
        assertEquals(listOf("sms_sent", "sos_confirmed"), lines.map { it["k"]!!.jsonPrimitive.content })
        val confirmed = lines.last()
        assertEquals(p.sosId, confirmed["sos"]!!.jsonPrimitive.content)
        assertEquals("SMS", confirmed["via"]!!.jsonPrimitive.content)
        assertEquals(7_500L, confirmed["m"]!!.jsonPrimitive.long)
        assertTrue(confirmed["t"]!!.jsonPrimitive.long > 1_700_000_000_000)
    }
}
