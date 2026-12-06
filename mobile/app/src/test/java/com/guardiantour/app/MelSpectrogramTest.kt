package com.guardiantour.app

import com.guardiantour.app.audio.MelSpectrogram
import com.guardiantour.app.audio.ModelConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Compares the on-device log-Mel features with librosa (fixture from ml/tools/gen_mel_fixture.py). */
class MelSpectrogramTest {
    @Test fun matchesLibrosa() {
        val text = javaClass.classLoader!!.getResource("mel_fixture.json")!!.readText()
        val cases = Json.parseToJsonElement(text).jsonObject["cases"]!!.jsonArray
        for (case in cases) {
            val c = case.jsonObject["config"]!!.jsonObject
            val cfg = ModelConfig(
                modelFile = "x", sampleRate = c["sr"]!!.jsonPrimitive.int, nFft = c["n_fft"]!!.jsonPrimitive.int,
                hopLength = c["hop"]!!.jsonPrimitive.int, nMels = c["n_mels"]!!.jsonPrimitive.int,
                nFrames = c["n_frames"]!!.jsonPrimitive.int, fmin = c["fmin"]!!.jsonPrimitive.double,
                fmax = c["fmax"]!!.jsonPrimitive.doubleOrNull, melHtk = c["htk"]!!.jsonPrimitive.boolean,
                melNorm = c["norm"]!!.jsonPrimitive.content.takeIf { it != "null" },
                labels = listOf("a"), distressLabels = emptyMap(),
            )
            val samples = case.jsonObject["samples"]!!.jsonArray.map { it.jsonPrimitive.float }.toFloatArray()
            assertEquals(cfg.windowSamples, samples.size)
            val expected = case.jsonObject["db"]!!.jsonArray.map { r -> r.jsonArray.map { it.jsonPrimitive.float } }
            val actual = MelSpectrogram(cfg).compute(samples)
            assertEquals(cfg.nMels, actual.size)
            assertEquals(cfg.nFrames, actual[0].size)
            var worst = 0f
            var sum = 0.0
            for (m in expected.indices) for (t in expected[m].indices) {
                val d = abs(expected[m][t] - actual[m][t]); worst = maxOf(worst, d); sum += d
            }
            val mean = sum / (cfg.nMels * cfg.nFrames)
            println("mel case n_mels=${cfg.nMels}: max |diff| = $worst dB, mean = $mean dB")
            // librosa computes the STFT in float32; we use float64. Allow small numeric drift.
            assertTrue("max diff $worst dB", worst < 0.05f)
        }
    }
}
