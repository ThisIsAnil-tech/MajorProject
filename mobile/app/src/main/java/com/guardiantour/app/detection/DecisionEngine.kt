package com.guardiantour.app.detection

import com.guardiantour.app.protocol.Trigger

/**
 * Audio SOS decision rule, paper Eq. (3)-(4):
 *   theta = 0.75 - 0.40 * risk / 100
 *   trigger when at least 2 of the last 3 windows have P(distress) >= theta.
 * After a trigger the engine stays quiet for [cooldownMs] so one incident
 * produces one SOS.
 */
class DecisionEngine(
    private val windowCount: Int = 3,
    private val required: Int = 2,
    private val cooldownMs: Long = 60_000,
) {
    data class WindowResult(val distress: Float, val label: Trigger?)
    data class Decision(val trigger: Trigger, val confidence: Int, val threshold: Float)

    private val recent = ArrayDeque<WindowResult>()
    private var lastFiredAt = Long.MIN_VALUE / 2

    companion object {
        fun threshold(risk: Int): Float = 0.75f - 0.40f * (risk.coerceIn(0, 100) / 100f)
    }

    /** Feed one classified window. Returns a decision when an SOS should be raised. */
    fun onWindow(result: WindowResult, risk: Int, nowMs: Long): Decision? {
        if (nowMs - lastFiredAt < cooldownMs) {
            // during cooldown nothing accumulates: a new SOS needs fresh evidence afterwards
            recent.clear()
            return null
        }
        recent.addLast(result)
        while (recent.size > windowCount) recent.removeFirst()
        val theta = threshold(risk)
        val hits = recent.filter { it.distress >= theta && it.label != null }
        if (hits.size < required) return null
        lastFiredAt = nowMs
        recent.clear()
        // most frequent distress label among the hits; ties go to the stronger detection
        val label = hits.groupBy { it.label!! }
            .maxWith(compareBy<Map.Entry<Trigger, List<WindowResult>>> { it.value.size }.thenBy { e -> e.value.maxOf { it.distress } })
            .key
        val conf = (hits.filter { it.label == label }.maxOf { it.distress } * 100).toInt().coerceIn(0, 100)
        return Decision(label, conf, theta)
    }

    fun reset() { recent.clear() }
}
