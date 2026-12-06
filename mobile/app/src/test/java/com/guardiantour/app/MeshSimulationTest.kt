package com.guardiantour.app

import com.guardiantour.app.data.SosPayload
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.UUID
import kotlin.math.hypot
import kotlin.random.Random

/**
 * Monte-Carlo evaluation of the mesh tier with the real MeshRouter (cf. the paper's
 * 500 randomized deployments). These parameters are OUR assumptions, stated here and
 * printed with the result — they are not the paper's:
 *  - 40, 100 or 200 phones with the app in a 1.5 km × 1.5 km area (trekking area / large park)
 *  - phone-to-phone range 80 m (Bluetooth/Wi-Fi outdoors, conservative)
 *  - cellular/internet only inside 3 random coverage patches of radius 150 m (~20 % of the area)
 *  - each phone walks up to 50 m per minute in a random direction; SOS sender is injured: does not move
 *  - the sender is placed anywhere; "direct" = the sender's own phone has signal (Tier 1/2 alone)
 *  - mesh success = direct, or the SOS reaches a phone with signal through the mesh in time
 */
class MeshSimulationTest {
    private data class Result(val direct: Boolean, val meshNow: Boolean, val mesh30: Boolean)

    private suspend fun runOnce(rnd: Random, n: Int): Result {
        val size = 1500.0; val range = 80.0
        val patches = List(3) { Triple(rnd.nextDouble(size), rnd.nextDouble(size), 150.0) }
        fun covered(x: Double, y: Double) = patches.any { (px, py, r) -> hypot(x - px, y - py) <= r }
        val pos = Array(n) { doubleArrayOf(rnd.nextDouble(size), rnd.nextDouble(size)) }
        val direct = covered(pos[0][0], pos[0][1])

        val sim = MeshSim()
        val names = List(n) { "p$it" }
        names.forEachIndexed { i, nm -> sim.node(nm, internet = covered(pos[i][0], pos[i][1])) }
        val linked = HashSet<Pair<Int, Int>>()
        suspend fun relink() {
            for (i in 0 until n) sim.nodes[names[i]]!!.internet = covered(pos[i][0], pos[i][1])
            for (i in 0 until n) for (j in i + 1 until n) {
                val near = hypot(pos[i][0] - pos[j][0], pos[i][1] - pos[j][1]) <= range
                val key = i to j
                if (near && key !in linked) { linked += key; sim.link(names[i], names[j]) }
                if (!near && key in linked) { linked -= key; sim.unlink(names[i], names[j]) }
            }
        }
        relink()
        val sos = SosPayload(
            sosId = UUID(rnd.nextLong(), rnd.nextLong()).toString(), userId = "65f1a2b3c4d5e6f708192a3b",
            lat = 30.0, lon = 78.0, accuracyM = 10, trigger = "SCREAM", confidence = 90, risk = 60,
            createdAt = sim.now / 1000, sig = "AAAAAAAAAAAAAAAA",
        )
        sim.nodes["p0"]!!.router.originate(sos); sim.run()
        val meshNow = direct || sim.allDelivered.isNotEmpty()
        repeat(30) {
            for (i in 1 until n) { // everyone but the injured sender keeps walking
                val a = rnd.nextDouble(0.0, 2 * Math.PI); val d = rnd.nextDouble(50.0)
                pos[i][0] = (pos[i][0] + d * kotlin.math.cos(a)).coerceIn(0.0, size)
                pos[i][1] = (pos[i][1] + d * kotlin.math.sin(a)).coerceIn(0.0, size)
            }
            relink()
            sim.advance(60_000)
        }
        val mesh30 = direct || sim.allDelivered.isNotEmpty()
        return Result(direct, meshNow, mesh30)
    }

    @Test fun fiveHundredRandomDeployments() = runBlocking {
        val runs = 500
        val lines = mutableListOf(
            "Mesh simulation: $runs random deployments per row, seed 42, 1.5 km x 1.5 km, 80 m radio range,",
            "~20 % of the area with signal, 30 min of people walking. Our assumptions, not the paper's.",
            String.format(Locale.US, "%-8s %-22s %-24s %-24s", "phones", "SMS/internet alone", "+ mesh, immediately", "+ mesh, within 30 min"),
        )
        val results = mutableMapOf<Int, Triple<Int, Int, Int>>()
        for (n in listOf(40, 100, 200)) {
            val rnd = Random(42)
            var d = 0; var now = 0; var later = 0
            repeat(runs) { val r = runOnce(rnd, n); if (r.direct) d++; if (r.meshNow) now++; if (r.mesh30) later++ }
            results[n] = Triple(d, now, later)
            lines += String.format(Locale.US, "%-8d %-22s %-24s %-24s", n,
                "%.1f %%".format(Locale.US, 100.0 * d / runs), "%.1f %%".format(Locale.US, 100.0 * now / runs),
                "%.1f %%".format(Locale.US, 100.0 * later / runs))
        }
        val report = lines.joinToString("\n")
        println(report)
        java.io.File("build/mesh-simulation.txt").writeText(report + "\n")
        for ((_, r) in results) assertTrue(r.third >= r.second && r.second >= r.first)
        // with more phones around, the mesh must add clearly over SMS/internet alone
        val (d, _, later) = results.getValue(200)
        assertTrue("mesh adds over direct at 200 phones", later > d + runs / 10)
    }
}
