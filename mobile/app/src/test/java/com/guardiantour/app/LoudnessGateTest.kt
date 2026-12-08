package com.guardiantour.app

import com.guardiantour.app.audio.ModelConfig
import com.guardiantour.app.audio.peakLevelDbfs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

class LoudnessGateTest {
    private val sr = 16000

    @Test fun fullScaleSineIsAboutMinus3Dbfs() {
        val x = FloatArray(sr) { sin(2 * PI * 1000 * it / sr).toFloat() }
        assertEquals(-3.01, peakLevelDbfs(x, sr), 0.05)
    }

    @Test fun silenceIsFarBelowTheGate() {
        assertTrue(peakLevelDbfs(FloatArray(sr), sr) < -100)
    }

    @Test fun shortLoudBurstInQuietWindowPassesTheGate() {
        // 2 s of faint hiss with a 150 ms loud burst: the loudest 100 ms decides
        val rnd = java.util.Random(1)
        val x = FloatArray(2 * sr) { (rnd.nextGaussian() * 1e-3).toFloat() } // about -60 dBFS
        for (i in 8000 until 8000 + 2400) x[i] = (0.3 * sin(2 * PI * 900 * i / sr)).toFloat()
        val level = peakLevelDbfs(x, sr)
        assertTrue("level $level", level > -20)
        assertTrue(peakLevelDbfs(x.copyOfRange(0, 8000), sr) < ModelConfig.DEFAULT_MIN_LEVEL_DBFS)
    }

    @Test fun shippedConfigHasTheGate() {
        val f = File("../../ml/models/model_config.json")
        assertEquals(-50.0, ModelConfig.parse(f.readText()).minLevelDbfs!!, 0.0)
    }
}
