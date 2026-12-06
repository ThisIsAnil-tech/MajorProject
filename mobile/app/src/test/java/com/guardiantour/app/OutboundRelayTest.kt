package com.guardiantour.app

import com.guardiantour.app.data.ApiException
import com.guardiantour.app.data.OutboundSmsDto
import com.guardiantour.app.gateway.OutboundRelay
import com.guardiantour.app.sos.SmsPacer
import com.guardiantour.app.sos.SmsResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class OutboundRelayTest {
    private fun msg(i: Int) = OutboundSmsDto("m$i", "+91900000000$i", "SOS from Asha #$i")

    @Test fun sendsEveryMessageAndReportsEachResult() = runBlocking {
        val sentTo = mutableListOf<String>()
        val reports = mutableListOf<Triple<String, Boolean, String?>>()
        val relay = OutboundRelay(
            fetch = { listOf(msg(0), msg(1), msg(2)) },
            report = { id, ok, err -> reports += Triple(id, ok, err) },
            sms = { to, _ -> sentTo += to; if (to.endsWith("1")) SmsResult.NO_SERVICE else SmsResult.OK },
            pacer = SmsPacer(minGapMs = 0),
        )
        assertEquals(OutboundRelay.Outcome.Done(sent = 2, failed = 1), relay.runOnce())
        assertEquals(3, sentTo.size)
        assertEquals(Triple("m1", false, "no_service"), reports[1])
        assertEquals(Triple("m0", true, null), reports[0])
    }

    @Test fun waitsForThePacerInsteadOfDroppingClaimedMessages() = runBlocking {
        var now = 0L
        var slept = 0L
        val relay = OutboundRelay(
            fetch = { listOf(msg(0), msg(1)) },
            report = { _, _, _ -> },
            sms = { _, _ -> SmsResult.OK },
            pacer = SmsPacer(minGapMs = 3_000),
            clock = { now },
            sleep = { ms -> slept += ms; now += ms },
        )
        assertEquals(OutboundRelay.Outcome.Done(2, 0), relay.runOnce())
        assertEquals(3_000L, slept)
    }

    @Test fun badTokenAndOfflineAreReported() = runBlocking {
        val noop: suspend (String, Boolean, String?) -> Unit = { _, _, _ -> }
        val bad = OutboundRelay({ throw ApiException(401, "Bad gateway token") }, noop, { _, _ -> SmsResult.OK })
        assertEquals(OutboundRelay.Outcome.BadToken, bad.runOnce())
        val off = OutboundRelay({ throw java.io.IOException("timeout") }, noop, { _, _ -> SmsResult.OK })
        assert(off.runOnce() is OutboundRelay.Outcome.Offline)
    }

    @Test fun reportFailureDoesNotStopTheBatch() = runBlocking {
        var sends = 0
        val relay = OutboundRelay(
            fetch = { listOf(msg(0), msg(1)) },
            report = { _, _, _ -> throw java.io.IOException("lost") },
            sms = { _, _ -> sends++; SmsResult.OK },
            pacer = SmsPacer(minGapMs = 0),
        )
        relay.runOnce()
        assertEquals(2, sends)
    }
}
