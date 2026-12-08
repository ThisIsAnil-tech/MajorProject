package com.guardiantour.app

import com.guardiantour.app.data.SosPayload
import com.guardiantour.app.mesh.MeshLink
import com.guardiantour.app.mesh.MeshRouter
import com.guardiantour.app.mesh.Uplink
import com.guardiantour.app.mesh.UplinkResult

/**
 * In-memory radio for mesh tests: real MeshRouter instances, links you add and remove,
 * and a message queue (like a real radio, sending never runs the receiver inline).
 */
class MeshSim(var now: Long = 1_000_000_000L) {
    inner class Node(val name: String, var internet: Boolean, val uplink: Uplink?) : MeshLink {
        val delivered = mutableListOf<SosPayload>()
        val acked = mutableListOf<String>()
        var pos: Pair<Double, Double>? = null
        val router = MeshRouter(
            link = this,
            uplink = uplink ?: Uplink { p -> if (this.internet) { delivered += p; UplinkResult.DELIVERED } else UplinkResult.FAILED },
            hasConnectivity = { this.internet },
            nodeId = name,
            clock = { now },
            onAck = { acked += it },
            position = { pos },
        )
        override suspend fun send(endpoint: String, bytes: ByteArray): Boolean {
            if (endpoint !in (links[name] ?: emptySet())) return false
            queue.addLast(Triple(name, endpoint, bytes)); sent++
            return true
        }
    }

    val nodes = LinkedHashMap<String, Node>()
    private val links = HashMap<String, MutableSet<String>>()
    private val queue = ArrayDeque<Triple<String, String, ByteArray>>()
    var sent = 0

    fun node(name: String, internet: Boolean = false, uplink: Uplink? = null) = Node(name, internet, uplink).also { nodes[name] = it }

    /** Endpoint ids are the peer's node name, for readable tests. */
    suspend fun link(a: String, b: String) {
        links.getOrPut(a) { mutableSetOf() } += b
        links.getOrPut(b) { mutableSetOf() } += a
        nodes[a]!!.router.onConnected(b)
        nodes[b]!!.router.onConnected(a)
        run()
    }

    suspend fun unlink(a: String, b: String) {
        links[a]?.remove(b); links[b]?.remove(a)
        nodes[a]!!.router.onDisconnected(b); nodes[b]!!.router.onDisconnected(a)
    }

    /** Deliver queued packets until the network is quiet. */
    suspend fun run(maxSteps: Int = 100_000) {
        var steps = 0
        while (queue.isNotEmpty()) {
            check(steps++ < maxSteps) { "mesh did not settle" }
            val (from, to, bytes) = queue.removeFirst()
            if (to in (links[from] ?: emptySet())) nodes[to]!!.router.onPacket(from, bytes)
        }
    }

    /** Let time pass and give every router a tick (retries, re-forwarding). */
    suspend fun advance(ms: Long) {
        now += ms
        nodes.values.forEach { it.router.tick() }
        run()
    }

    val allDelivered get() = nodes.values.flatMap { it.delivered }
}
