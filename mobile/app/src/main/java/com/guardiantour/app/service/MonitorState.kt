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
    val gpsActive: Boolean = false,
    val stillCount: Int = 0,
    val inZone: String? = null,
    val zonesCached: Int = 0,
    val lastFixAccuracyM: Float? = null,
    val meshActive: Boolean = false,
    val meshProblem: String? = null,
    val meshNeighbours: Int = 0,
    val meshWaiting: Int = 0,
    val meshRelayed: Int = 0,
    val meshPeers: List<com.guardiantour.app.mesh.MeshRouter.Peer> = emptyList(),
    val meshMyHops: Int? = null,
    val meshLastRelayAt: Long? = null,
    /** Last GPS fix (for the map). */
    val lat: Double? = null,
    val lon: Double? = null,
) {
    companion object { val flow = MutableStateFlow(MonitorState()) }
}
