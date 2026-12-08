package com.guardiantour.app

import com.guardiantour.app.data.SosPayload
import com.guardiantour.app.mesh.MeshPacket
import com.guardiantour.app.mesh.MeshRouter
import com.guardiantour.app.mesh.Uplink
import com.guardiantour.app.mesh.UplinkResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class MeshRouterTest {
    private fun sos(sim: MeshSim, id: String = UUID.randomUUID().toString()) = SosPayload(
        sosId = id, userId = "65f1a2b3c4d5e6f708192a3b", lat = 30.0869, lon = 78.2676, accuracyM = 10,
        trigger = "MANUAL", confidence = null, risk = 50, createdAt = sim.now / 1000, sig = "AAAAAAAAAAAAAAAA",
    )

    @Test fun costIsPaperEquation10() {
        assertEquals(2, MeshRouter.cost(2, MeshRouter.Neighbour(hasConnectivity = true)))
        assertEquals(2 + 3 + 1, MeshRouter.cost(2, MeshRouter.Neighbour(hasConnectivity = false, hopsToGateway = 3)))
        assertEquals(2 + 8, MeshRouter.cost(2, MeshRouter.Neighbour(hasConnectivity = false, hopsToGateway = null)))
    }

    @Test fun multiHopChainReachesTheInternetAndAcksComeBack() = runBlocking {
        val sim = MeshSim()
        sim.node("A"); sim.node("B"); sim.node("C"); sim.node("D", internet = true)
        sim.link("A", "B"); sim.link("B", "C"); sim.link("C", "D")
        assertEquals(3, sim.nodes["A"]!!.router.stats().myHops) // distance vector: A -> B -> C -> D

        val p = sos(sim)
        sim.nodes["A"]!!.router.originate(p); sim.run()

        val up = sim.allDelivered.single()
        assertEquals(p.sosId, up.sosId)
        assertEquals("MESH", up.tier)
        assertEquals(3, up.hopCount) // relays B, C, D
        assertEquals(p.sig, up.sig) // signed fields untouched
        assertEquals(listOf(p.sosId), sim.nodes["A"]!!.acked) // the originator learns it got through
        assertEquals(0, sim.nodes["B"]!!.router.stats().waiting)
    }

    @Test fun relaysRecordTheRouteWithCoarsePositions() = runBlocking {
        val sim = MeshSim()
        sim.node("A"); sim.node("B"); sim.node("C", internet = true)
        sim.link("A", "B"); sim.link("B", "C")
        sim.nodes["B"]!!.pos = 30.7352119 to 79.0668891 // C has no fix yet
        sim.nodes["A"]!!.router.originate(sos(sim)); sim.run()

        val route = sim.allDelivered.single().route!!
        assertEquals(listOf("B", "C"), route.map { it.node })
        assertEquals(30.735, route[0].lat!!, 0.0) // rounded to ~100 m
        assertEquals(79.067, route[0].lon!!, 0.0)
        assertEquals(null, route[1].lat)
    }

    @Test fun aStarPrefersTheNeighbourWithInternet() = runBlocking {
        val sim = MeshSim()
        sim.node("A"); sim.node("B"); sim.node("C"); sim.node("G", internet = true)
        sim.link("A", "B"); sim.link("A", "C"); sim.link("C", "G") // C is 1 hop from the internet, B knows nothing
        sim.nodes["A"]!!.router.originate(sos(sim)); sim.run()
        assertEquals(1, sim.allDelivered.size)
        assertEquals(2, sim.allDelivered.single().hopCount) // A -> C -> G, never via B
        assertEquals(0, sim.nodes["B"]!!.router.stats().held)
    }

    @Test fun ringDoesNotLoopAndUploadsOnce() = runBlocking {
        val sim = MeshSim()
        listOf("A", "B", "C", "D").forEach { sim.node(it) }
        sim.link("A", "B"); sim.link("B", "C"); sim.link("C", "D"); sim.link("D", "A")
        sim.nodes["A"]!!.router.originate(sos(sim)); sim.run()
        repeat(10) { sim.advance(61_000) } // retries try every neighbour once, then stop
        assertTrue(sim.allDelivered.isEmpty())
        assertTrue("packets: ${sim.sent}", sim.sent < 200)
    }

    @Test fun ttlLimitsHops() = runBlocking {
        val sim = MeshSim()
        val names = (0..10).map { "N$it" }
        names.forEachIndexed { i, n -> sim.node(n, internet = i == 10) }
        names.zipWithNext().forEach { (a, b) -> sim.link(a, b) }
        sim.nodes["N0"]!!.router.originate(sos(sim)); sim.run()
        repeat(5) { sim.advance(61_000) }
        assertTrue("10 hops is beyond TTL 8", sim.allDelivered.isEmpty())
    }

    @Test fun storeAndForwardWhenANeighbourAppearsLater() = runBlocking {
        val sim = MeshSim()
        sim.node("A"); sim.node("B"); sim.node("G", internet = true)
        sim.nodes["A"]!!.router.originate(sos(sim)); sim.run()
        sim.advance(10 * 60_000) // alone for 10 minutes: held, not lost
        assertEquals(1, sim.nodes["A"]!!.router.stats().waiting)

        sim.link("A", "B") // a hiker walks past, carries it...
        sim.unlink("A", "B")
        sim.advance(30 * 60_000)
        assertTrue(sim.allDelivered.isEmpty())
        sim.link("B", "G") // ...and later meets someone with signal
        assertEquals(1, sim.allDelivered.size)
    }

    @Test fun relayThatGetsInternetLaterUploads() = runBlocking {
        val sim = MeshSim()
        sim.node("A"); sim.node("B")
        sim.link("A", "B")
        sim.nodes["A"]!!.router.originate(sos(sim)); sim.run()
        assertTrue(sim.allDelivered.isEmpty())
        sim.nodes["B"]!!.internet = true
        sim.advance(1_000)
        assertEquals(1, sim.allDelivered.size)
        assertEquals(1, sim.nodes["A"]!!.acked.size)
    }

    @Test fun fallsBackToTheNextNeighbourWhenTheBestOneIsADeadEnd() = runBlocking {
        val sim = MeshSim()
        sim.node("A"); sim.node("B"); sim.node("C"); sim.node("G", internet = true)
        sim.link("A", "B"); sim.link("A", "C")
        // B claims to be next to the internet, then loses that link: a dead end
        sim.link("B", "G"); sim.unlink("B", "G")
        sim.nodes["G"]!!.internet = false
        sim.nodes["A"]!!.router.originate(sos(sim)); sim.run()
        sim.nodes["G"]!!.internet = true
        sim.link("C", "G")
        sim.advance(61_000) // no ACK from B within the retry time -> try C
        assertEquals(1, sim.allDelivered.size)
    }

    @Test fun ownSosConfirmedOverInternetStopsTheMesh() = runBlocking {
        val sim = MeshSim()
        sim.node("A"); sim.node("B")
        sim.link("A", "B")
        val p = sos(sim)
        sim.nodes["A"]!!.router.originate(p); sim.run()
        sim.nodes["A"]!!.router.confirmed(p.sosId); sim.run()
        assertEquals(0, sim.nodes["A"]!!.router.stats().waiting)
        assertEquals(0, sim.nodes["B"]!!.router.stats().waiting) // B got the ACK and stops too
    }

    @Test fun rejectedPacketsAreDroppedAndOldOnesIgnored() = runBlocking {
        val sim = MeshSim()
        sim.node("A"); sim.node("R", uplink = Uplink { UplinkResult.REJECTED })
        sim.link("A", "R")
        sim.nodes["A"]!!.router.originate(sos(sim)); sim.run()
        assertEquals(0, sim.nodes["R"]!!.router.stats().held)

        val stale = sos(sim).copy(createdAt = sim.now / 1000 - 25 * 3600)
        val pkt = MeshPacket(MeshPacket.SOS, ttl = 8, path = listOf("X"), sos = stale)
        sim.nodes["R"]!!.router.onPacket("A", pkt.encode())
        assertEquals(0, sim.nodes["R"]!!.router.stats().held)
    }

    @Test fun malformedAndOversizedPacketsAreIgnored() = runBlocking {
        assertNull(MeshPacket.decode("not json".encodeToByteArray()))
        assertNull(MeshPacket.decode(ByteArray(MeshPacket.MAX_BYTES + 1)))
        val sim = MeshSim()
        sim.node("A")
        sim.nodes["A"]!!.router.onPacket("X", "{\"type\":\"SOS\"}".encodeToByteArray())
        assertFalse(sim.nodes["A"]!!.router.stats().held > 0)
    }

    @Test fun heldPacketsSurviveARestart() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val store = com.guardiantour.app.mesh.FileMeshStore(dir)
        val noLink = object : com.guardiantour.app.mesh.MeshLink { override suspend fun send(endpoint: String, bytes: ByteArray) = false }
        val r1 = MeshRouter(noLink, { UplinkResult.FAILED }, { false }, store)
        val p = sos(MeshSim(System.currentTimeMillis()))
        r1.originate(p)
        val r2 = MeshRouter(noLink, { UplinkResult.FAILED }, { false }, store) // app restarted
        assertTrue(r2.isHeld(p.sosId))
        dir.deleteRecursively()
        Unit
    }
}
