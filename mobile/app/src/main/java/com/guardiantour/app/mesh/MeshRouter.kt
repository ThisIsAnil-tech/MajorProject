package com.guardiantour.app.mesh

import com.guardiantour.app.eval.FieldLog
import com.guardiantour.app.data.ApiClient
import com.guardiantour.app.data.RouteHop
import com.guardiantour.app.data.SosPayload
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import kotlin.random.Random

/** Mesh wire format (docs/sos-protocol.md §4.3). One JSON object per payload. */
@Serializable
data class MeshPacket(
    val type: String,
    val ttl: Int = 0,
    val path: List<String> = emptyList(),
    val sos: SosPayload? = null,
    @SerialName("has_connectivity") val hasConnectivity: Boolean = false,
    @SerialName("hops_to_gateway") val hopsToGateway: Int? = null,
    @SerialName("sos_id") val sosId: String? = null,
) {
    companion object {
        const val HELLO = "HELLO"
        const val SOS = "SOS"
        const val ACK = "ACK"
        const val MAX_BYTES = 4096

        fun decode(bytes: ByteArray): MeshPacket? =
            if (bytes.size > MAX_BYTES) null
            else runCatching { ApiClient.json.decodeFromString(serializer(), bytes.decodeToString()) }.getOrNull()
    }

    fun encode(): ByteArray = ApiClient.json.encodeToString(serializer(), this).encodeToByteArray()
}

/** The radio. Implemented with Nearby Connections on phones and in memory in tests. */
interface MeshLink {
    suspend fun send(endpoint: String, bytes: ByteArray): Boolean
}

/** What a relay does with a packet when it has a way out of the mesh. */
fun interface Uplink {
    suspend fun deliver(p: SosPayload): UplinkResult
}

enum class UplinkResult {
    /** The server accepted it (new or duplicate). */
    DELIVERED,
    /** Handed to the SMS network: not confirmed, keep it for the internet later. */
    SMS_SENT,
    /** The server refused it for good (bad signature, invalid): drop it. */
    REJECTED,
    /** Could not reach anything right now. */
    FAILED,
}

/** Held packets survive app restarts (store-and-forward). */
interface MeshStore {
    fun load(): List<MeshRouter.Held>
    fun save(all: List<MeshRouter.Held>)
}

class FileMeshStore(dir: File) : MeshStore {
    private val f = File(dir, "mesh_store.json")
    private val ser = kotlinx.serialization.builtins.ListSerializer(MeshRouter.Held.serializer())
    @Synchronized override fun load(): List<MeshRouter.Held> =
        runCatching { ApiClient.json.decodeFromString(ser, f.readText()) }.getOrDefault(emptyList())
    @Synchronized override fun save(all: List<MeshRouter.Held>) {
        val tmp = File(f.path + ".tmp")
        tmp.writeText(ApiClient.json.encodeToString(ser, all))
        tmp.renameTo(f)
    }
}

class MemoryMeshStore : MeshStore {
    private var data: List<MeshRouter.Held> = emptyList()
    override fun load() = data
    override fun save(all: List<MeshRouter.Held>) { data = all }
}

/**
 * Tier 3: delay-tolerant multi-hop relay of signed SOS packets between nearby phones.
 *
 * Next hop (paper Algorithm 3 / Eq. 10): cost(n) = hop_count + ĥ(n),
 * ĥ(n) = 0 if n has internet, else n.hops_to_gateway + 1, unknown = TTL.
 * The best neighbour gets the packet first; if no ACK comes back within [retryMs]
 * the next-best untried neighbour gets it (store-and-forward until an ACK or expiry).
 * Relays cannot verify signatures (they do not hold the key) and never change signed
 * fields; the server rejects anything forged.
 */
class MeshRouter(
    private val link: MeshLink,
    private val uplink: Uplink,
    private val hasConnectivity: () -> Boolean,
    private val store: MeshStore = MemoryMeshStore(),
    val nodeId: String = randomNodeId(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttl: Int = 8,
    private val retryMs: Long = 60_000,
    private val helloEveryMs: Long = 30_000,
    private val maxHeld: Int = 200,
    private val maxAgeS: Long = 24 * 3600,
    private val onAck: (sosId: String) -> Unit = {},
    /** This phone's last known position, added (rounded to ~100 m) to SOS it relays. */
    private val position: () -> Pair<Double, Double>? = { null },
) {
    companion object {
        fun randomNodeId(): String = Random.nextLong().toULong().toString(16).padStart(16, '0').take(8)

        /** Paper Eq. (10). */
        fun cost(hopCount: Int, n: Neighbour, ttl: Int = 8): Int {
            val h = when {
                n.hasConnectivity -> 0
                n.hopsToGateway == null -> ttl
                else -> n.hopsToGateway + 1
            }
            return hopCount + h
        }
    }

    data class Neighbour(val hasConnectivity: Boolean = false, val hopsToGateway: Int? = null, val seenAt: Long = 0)

    @Serializable
    data class Held(
        val packet: MeshPacket,
        val from: String? = null,
        val heldAt: Long,
        val own: Boolean = false,
        val tried: List<String> = emptyList(),
        val lastSentAt: Long = 0,
        val acked: Boolean = false,
        val delivered: Boolean = false,
        val smsSent: Boolean = false,
        val uplinkAttempts: Int = 0,
    ) {
        val sosId get() = packet.sos!!.sosId
    }

    data class Stats(
        val neighbours: Int, val held: Int, val waiting: Int, val relayed: Int, val delivered: Int, val myHops: Int?,
        val lastRelayAt: Long? = null,
    )

    /** A neighbour as the Mesh screen shows it; [cost] is paper Eq. (10) for a new SOS (hop 0). */
    data class Peer(val id: String, val hasConnectivity: Boolean, val hopsToGateway: Int?, val cost: Int)

    private val lock = Mutex()
    private val neighbours = LinkedHashMap<String, Neighbour>()
    private val held = LinkedHashMap<String, Held>().apply { store.load().forEach { put(it.sosId, it) } }
    private var lastHelloAt = 0L
    private var lastHelloSent: Pair<Boolean, Int?>? = null
    private var relayed = 0
    private var delivered = 0
    private var lastRelayAt: Long? = null

    /** My distance (in hops) to a phone with internet, from neighbours' HELLOs. */
    private fun myHops(): Int? =
        if (hasConnectivity()) 0
        else neighbours.values.mapNotNull { n -> if (n.hasConnectivity) 1 else n.hopsToGateway?.plus(1) }
            .filter { it <= ttl }.minOrNull()

    private fun hello() = MeshPacket(MeshPacket.HELLO, hasConnectivity = hasConnectivity(), hopsToGateway = myHops())

    private fun persist() = store.save(held.values.toList())

    suspend fun stats(): Stats = lock.withLock {
        Stats(neighbours.size, held.size, held.values.count { !it.acked && !it.delivered }, relayed, delivered, myHops(), lastRelayAt)
    }

    /** Neighbours, best next hop first. */
    suspend fun peers(): List<Peer> = lock.withLock {
        neighbours.map { (id, n) -> Peer(id, n.hasConnectivity, n.hopsToGateway, cost(0, n, ttl)) }.sortedBy { it.cost }
    }

    suspend fun isHeld(sosId: String) = lock.withLock { held.containsKey(sosId) }

    // ---------------- events from the radio ----------------

    suspend fun onConnected(endpoint: String) {
        lock.withLock { neighbours[endpoint] = Neighbour(seenAt = clock()) }
        FieldLog.log("mesh_connected", "peer" to endpoint)
        link.send(endpoint, hello().encode())
        // also tell it about deliveries it may be holding copies of
        lock.withLock { held.values.filter { it.acked }.map { it.sosId } }
            .forEach { link.send(endpoint, MeshPacket(MeshPacket.ACK, sosId = it).encode()) }
        tick()
    }

    suspend fun onDisconnected(endpoint: String) {
        lock.withLock { neighbours.remove(endpoint) }
        FieldLog.log("mesh_disconnected", "peer" to endpoint)
    }

    suspend fun onPacket(from: String, bytes: ByteArray) {
        val p = MeshPacket.decode(bytes) ?: return
        when (p.type) {
            MeshPacket.HELLO -> {
                lock.withLock { neighbours[from] = Neighbour(p.hasConnectivity, p.hopsToGateway?.coerceIn(0, ttl), clock()) }
                tick()
            }
            MeshPacket.SOS -> receiveSos(from, p)
            MeshPacket.ACK -> p.sosId?.let { receiveAck(from, it) }
        }
    }

    // ---------------- my own SOS ----------------

    /** Tier 3 entry point for this phone's own SOS. */
    suspend fun originate(sos: SosPayload) {
        lock.withLock {
            if (held.containsKey(sos.sosId)) return@withLock
            val packet = MeshPacket(MeshPacket.SOS, ttl = ttl, path = listOf(nodeId), sos = sos.copy(tier = "MESH", hopCount = 0))
            held[sos.sosId] = Held(packet, heldAt = clock(), own = true)
            persist()
        }
        tick()
    }

    /** The server confirmed this SOS (e.g. our own, over the internet): stop relaying, tell neighbours. */
    suspend fun confirmed(sosId: String) {
        val had = lock.withLock {
            val h = held[sosId] ?: return@withLock false
            if (h.acked) return@withLock false
            held[sosId] = h.copy(acked = true); persist(); true
        }
        if (had) broadcastAck(sosId)
    }

    // ---------------- relaying ----------------

    private suspend fun receiveSos(from: String, p: MeshPacket) {
        val sos = p.sos ?: return
        if (p.ttl <= 0 || nodeId in p.path || p.path.size > ttl + 1) return // expired or a loop
        if (sos.createdAt < clock() / 1000 - maxAgeS) return
        var ackBack = false
        val stored = lock.withLock {
            val existing = held[sos.sosId]
            if (existing != null) {
                ackBack = existing.acked
                return@withLock false
            }
            if (held.size >= maxHeld) evictOldest()
            val next = p.copy(ttl = p.ttl - 1, path = p.path + nodeId, sos = sos.copy(tier = "MESH", hopCount = sos.hopCount + 1, route = (sos.route.orEmpty() + myHop()).takeLast(16)))
            held[sos.sosId] = Held(next, from = from, heldAt = clock())
            persist()
            FieldLog.log("mesh_received", "sos" to sos.sosId, "hop" to next.sos!!.hopCount, "ttl" to next.ttl)
            true
        }
        if (ackBack) link.send(from, MeshPacket(MeshPacket.ACK, sosId = sos.sosId).encode())
        if (stored) tick()
    }

    private fun myHop(): RouteHop {
        val pos = position()
        fun r(v: Double) = Math.round(v * 1000) / 1000.0
        return RouteHop(nodeId, pos?.first?.let(::r), pos?.second?.let(::r), clock())
    }

    private fun evictOldest() {
        // drop finished copies first, then the oldest relayed (never our own)
        val victim = held.values.filter { it.acked || it.delivered }.minByOrNull { it.heldAt }
            ?: held.values.filter { !it.own }.minByOrNull { it.heldAt }
        victim?.let { held.remove(it.sosId) }
    }

    private suspend fun receiveAck(from: String, sosId: String) {
        val spread = lock.withLock {
            val h = held[sosId] ?: return@withLock false
            if (h.acked) return@withLock false
            held[sosId] = h.copy(acked = true)
            persist()
            true
        }
        if (!spread) return
        FieldLog.log("mesh_ack", "sos" to sosId)
        onAck(sosId)
        broadcastAck(sosId, except = from)
    }

    private suspend fun broadcastAck(sosId: String, except: String? = null) {
        val targets = lock.withLock { neighbours.keys.filter { it != except } }
        val bytes = MeshPacket(MeshPacket.ACK, sosId = sosId).encode()
        targets.forEach { link.send(it, bytes) }
    }

    /**
     * Do all pending work: HELLO when my state changed (or periodically), upload held
     * packets if I have a way out, otherwise forward them along the cheapest path.
     */
    suspend fun tick() {
        val now = clock()
        // 1. advertise my state
        val (helloTargets, helloBytes) = lock.withLock {
            val h = hello()
            val state = h.hasConnectivity to h.hopsToGateway
            if (state != lastHelloSent || now - lastHelloAt >= helloEveryMs) {
                lastHelloSent = state; lastHelloAt = now
                neighbours.keys.toList() to h.encode()
            } else emptyList<String>() to null
        }
        helloBytes?.let { b -> helloTargets.forEach { link.send(it, b) } }

        // 2. expire
        lock.withLock {
            val tooOld = held.values.filter { it.packet.sos!!.createdAt < now / 1000 - maxAgeS }
            if (tooOld.isNotEmpty()) { tooOld.forEach { held.remove(it.sosId) }; persist() }
        }

        val work = lock.withLock { held.values.filter { !it.acked && !it.delivered } }
        for (h in work) {
            // 3. a way out: hand it to the server (relays) — own SOS uploads go through the outbox
            if (!h.own && (hasConnectivity() || !h.smsSent)) {
                when (uplink.deliver(h.packet.sos!!)) {
                    UplinkResult.DELIVERED -> {
                        FieldLog.log("mesh_uploaded", "sos" to h.sosId, "hop" to h.packet.sos!!.hopCount)
                        lock.withLock { held[h.sosId] = h.copy(delivered = true, acked = true); delivered++; lastRelayAt = clock(); persist() }
                        onAck(h.sosId)
                        broadcastAck(h.sosId)
                        continue
                    }
                    UplinkResult.REJECTED -> {
                        lock.withLock { held.remove(h.sosId); persist() }
                        continue
                    }
                    UplinkResult.SMS_SENT -> lock.withLock { held[h.sosId] = h.copy(smsSent = true, uplinkAttempts = h.uplinkAttempts + 1); persist() }
                    UplinkResult.FAILED -> Unit
                }
            }
            // 4. A*-guided next hop, store-and-forward with fallback to the next-best neighbour
            forward(h.sosId, now)
        }
    }

    private suspend fun forward(sosId: String, now: Long) {
        val (target, bytes) = lock.withLock {
            val h = held[sosId] ?: return
            if (h.acked || h.packet.ttl <= 0) return
            if (h.lastSentAt != 0L && now - h.lastSentAt < retryMs) return // wait for an ACK
            val hop = h.packet.sos!!.hopCount
            val best = neighbours.entries
                .filter { (ep, _) -> ep != h.from && ep !in h.tried }
                .minByOrNull { (_, n) -> cost(hop, n, ttl) } ?: return
            held[sosId] = h.copy(tried = h.tried + best.key, lastSentAt = now)
            persist()
            best.key to h.packet.encode()
        }
        val ok = link.send(target, bytes)
        FieldLog.log("mesh_forward", "sos" to sosId, "to" to target, "ok" to ok)
        if (ok) lock.withLock { relayed++; lastRelayAt = clock() }
    }
}
