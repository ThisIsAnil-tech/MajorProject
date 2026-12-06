package com.guardiantour.app.detection

import com.guardiantour.app.geo.Geo

/**
 * Abnormal-stoppage detector, paper Algorithm 2 with counter debouncing:
 *   every check: if distance(cur, last) < dMin and cur is in a high-risk zone -> n++ else n = 0
 *   alert when n >= nLimit.
 * Defaults give ~20 minutes without moving inside a high-risk zone (paper: real
 * incapacitation stops were >= 25 min; short meal breaks caused the false alarms).
 * Fixes with poor accuracy are skipped: they can neither prove movement nor stillness.
 */
class GpsAnalyzer(
    private val dMinM: Double = 25.0,
    private val nLimit: Int = 20,
    private val maxAccuracyM: Float = 50f,
) {
    data class Fix(val lat: Double, val lon: Double, val accuracyM: Float)

    private var last: Fix? = null
    var count = 0
        private set

    /** Returns true when an abnormal-stoppage alert should be raised. */
    fun onFix(fix: Fix, inHighRiskZone: Boolean): Boolean {
        if (fix.accuracyM > maxAccuracyM) return false
        val prev = last
        last = fix
        if (prev == null) return false
        val moved = Geo.haversineM(prev.lat, prev.lon, fix.lat, fix.lon)
        count = if (moved < dMinM && inHighRiskZone) count + 1 else 0
        if (count >= nLimit) {
            count = 0
            return true
        }
        return false
    }

    fun reset() { last = null; count = 0 }
}
