package com.guardiantour.app.geo

import com.guardiantour.app.data.ApiClient
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

@Serializable
data class Polygon(val type: String = "Polygon", val coordinates: List<List<List<Double>>>)

@Serializable
data class Zone(
    val id: String,
    val name: String,
    val polygon: Polygon,
    @SerialName("min_risk") val minRisk: Int = 60,
    val active: Boolean = true,
)

/**
 * High-risk zones cached on the phone so GPS anomaly detection works offline.
 * Refreshed from the server for a box of +-[RADIUS_DEG] around the user.
 */
class ZoneRepository(dir: File) {
    private val file = File(dir, "zones.json")
    @Volatile private var zones: List<Zone> = load()

    companion object { const val RADIUS_DEG = 0.5 } // ~55 km

    private fun load(): List<Zone> = runCatching {
        ApiClient.json.decodeFromString(ListSerializer(Zone.serializer()), file.readText())
    }.getOrDefault(emptyList())

    fun all(): List<Zone> = zones

    fun replace(list: List<Zone>) {
        zones = list.filter { it.active }
        val tmp = File(file.parentFile, "zones.json.tmp")
        tmp.writeText(ApiClient.json.encodeToString(ListSerializer(Zone.serializer()), zones))
        tmp.renameTo(file)
    }

    /** The highest-risk active zone containing the point, or null. */
    fun zoneAt(lat: Double, lon: Double): Zone? =
        zones.filter { Geo.inPolygon(lat, lon, it.polygon.coordinates) }.maxByOrNull { it.minRisk }
}
