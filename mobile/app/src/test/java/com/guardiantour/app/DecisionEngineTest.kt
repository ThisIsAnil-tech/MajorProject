package com.guardiantour.app

import com.guardiantour.app.detection.DecisionEngine
import com.guardiantour.app.detection.DecisionEngine.WindowResult
import com.guardiantour.app.protocol.Trigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DecisionEngineTest {
    private fun w(p: Float, t: Trigger? = Trigger.SCREAM) = WindowResult(p, t)

    @Test fun thresholdFollowsPaperEq3() {
        assertEquals(0.75f, DecisionEngine.threshold(0), 1e-6f)
        assertEquals(0.55f, DecisionEngine.threshold(50), 1e-6f)
        assertEquals(0.35f, DecisionEngine.threshold(100), 1e-6f)
        assertEquals(0.35f, DecisionEngine.threshold(250), 1e-6f)
    }

    @Test fun singleWindowNeverTriggers() {
        val e = DecisionEngine()
        assertNull(e.onWindow(w(0.99f), 0, 1000))
        assertNull(e.onWindow(w(0.10f), 0, 2000))
        assertNull(e.onWindow(w(0.10f), 0, 3000))
    }

    @Test fun twoOfThreeTriggers() {
        val e = DecisionEngine()
        assertNull(e.onWindow(w(0.80f), 0, 1000))
        assertNull(e.onWindow(w(0.20f), 0, 2000))
        val d = e.onWindow(w(0.90f), 0, 3000)
        assertNotNull(d)
        assertEquals(Trigger.SCREAM, d!!.trigger)
        assertEquals(90, d.confidence)
    }

    @Test fun riskLowersThreshold() {
        val calm = DecisionEngine(); val risky = DecisionEngine()
        for ((i, p) in listOf(0.5f, 0.5f).withIndex()) {
            assertNull(calm.onWindow(w(p), 0, i * 1000L))
            if (i == 1) assertNotNull(risky.onWindow(w(p), 100, i * 1000L)) else assertNull(risky.onWindow(w(p), 100, i * 1000L))
        }
    }

    @Test fun hitsMustBeWithinLastThreeWindows() {
        val e = DecisionEngine()
        e.onWindow(w(0.9f), 0, 1000)
        e.onWindow(w(0.1f), 0, 2000)
        e.onWindow(w(0.1f), 0, 3000)
        assertNull(e.onWindow(w(0.9f), 0, 4000)) // first hit slid out of the window
    }

    @Test fun cooldownPreventsRepeatSos() {
        val e = DecisionEngine(cooldownMs = 60_000)
        e.onWindow(w(0.9f), 0, 0)
        assertNotNull(e.onWindow(w(0.9f), 0, 1000))
        e.onWindow(w(0.9f), 0, 2000)
        assertNull(e.onWindow(w(0.9f), 0, 3000))
        e.onWindow(w(0.9f), 0, 62_000)
        assertNotNull(e.onWindow(w(0.9f), 0, 63_000))
    }

    @Test fun backgroundLabelNeverTriggers() {
        val e = DecisionEngine()
        e.onWindow(w(0.99f, null), 0, 0)
        assertNull(e.onWindow(w(0.99f, null), 0, 1000))
    }

    @Test fun majorityLabelWins() {
        val e = DecisionEngine()
        e.onWindow(w(0.8f, Trigger.GLASS_BREAK), 0, 0)
        e.onWindow(w(0.1f, Trigger.SCREAM), 0, 1000)
        val d = e.onWindow(w(0.85f, Trigger.GLASS_BREAK), 0, 2000)!!
        assertEquals(Trigger.GLASS_BREAK, d.trigger)
        assertEquals(85, d.confidence)
    }

    @Test fun tieGoesToStrongerDetection() {
        val e = DecisionEngine()
        e.onWindow(w(0.8f, Trigger.GLASS_BREAK), 0, 0)
        val d = e.onWindow(w(0.9f, Trigger.SCREAM), 0, 1000)!!
        assertEquals(Trigger.SCREAM, d.trigger)
    }
}
