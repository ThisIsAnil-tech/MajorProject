package com.guardiantour.app.sos

import com.guardiantour.app.data.ApiClient
import com.guardiantour.app.data.SosPayload
import kotlinx.serialization.Serializable
import java.io.File

/**
 * Persistent queue of SOS messages (one JSON file each). An SOS stays here until the
 * server confirms it, so it survives app restarts, reboots and long periods offline.
 */
class Outbox(dir: File) {
    private val root = File(dir, "outbox").apply { mkdirs() }

    @Serializable
    data class Entry(
        val payload: SosPayload,
        val status: String = PENDING, // PENDING -> SENT | REJECTED ; CANCELLED by user
        val attempts: Int = 0,
        val lastError: String? = null,
        val sentVia: String? = null,
        val eventId: String? = null,
        val queuedAt: Long = System.currentTimeMillis(),
        /** When the last SMS copy was handed to the network (Tier 2), and how many were sent. */
        val smsSentAt: Long? = null,
        val smsCount: Int = 0,
        /** Tier 3: when it was handed to the mesh, and whether a relay reported it delivered. */
        val meshAt: Long? = null,
        val meshAcked: Boolean = false,
    )

    companion object {
        const val PENDING = "PENDING"
        const val SENT = "SENT"
        const val REJECTED = "REJECTED"
        const val CANCELLED = "CANCELLED"
    }

    private fun file(id: String) = File(root, "$id.json")

    @Synchronized
    fun put(e: Entry) {
        val tmp = File(root, "${e.payload.sosId}.tmp")
        tmp.writeText(ApiClient.json.encodeToString(Entry.serializer(), e))
        tmp.renameTo(file(e.payload.sosId)) // atomic on the same filesystem
    }

    @Synchronized
    fun get(id: String): Entry? = file(id).takeIf { it.exists() }?.let {
        runCatching { ApiClient.json.decodeFromString(Entry.serializer(), it.readText()) }.getOrNull()
    }

    @Synchronized
    fun all(): List<Entry> = (root.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray())
        .mapNotNull { f -> runCatching { ApiClient.json.decodeFromString(Entry.serializer(), f.readText()) }.getOrNull() }
        .sortedByDescending { it.queuedAt }

    fun pending(): List<Entry> = all().filter { it.status == PENDING }

    @Synchronized
    fun update(id: String, change: (Entry) -> Entry) { get(id)?.let { put(change(it)) } }

    /** Keep the history bounded. */
    @Synchronized
    fun prune(keep: Int = 50) {
        all().filter { it.status != PENDING }.drop(keep).forEach { file(it.payload.sosId).delete() }
    }
}
