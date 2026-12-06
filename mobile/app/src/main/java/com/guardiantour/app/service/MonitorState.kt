package com.guardiantour.app.service

import kotlinx.coroutines.flow.MutableStateFlow

/** Live status shown on the home screen. */
data class MonitorState(
    val running: Boolean = false,
    val audioActive: Boolean = false,
    val audioProblem: String? = null,
    val lastDistress: Float = 0f,
    val lastLabel: String? = null,
    val lastInferenceMs: Long = 0,
    val threshold: Float = 0.75f,
    val risk: Int = 0,
    val zoneName: String? = null,
    val riskUpdatedAt: Long = 0,
) {
    companion object { val flow = MutableStateFlow(MonitorState()) }
}
