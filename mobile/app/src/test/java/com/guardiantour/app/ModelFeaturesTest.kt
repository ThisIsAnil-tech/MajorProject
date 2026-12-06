package com.guardiantour.app

import com.guardiantour.app.audio.MelSpectrogram
import com.guardiantour.app.audio.ModelConfig
import com.guardiantour.app.audio.normaliseFeatures
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * The shipped model + config must get exactly the features it was trained on.
 * Fixture: ml/tools/gen_model_fixture.py (uses ml/train_audio_model.py's own feature code).
 */
class ModelFeaturesTest {
    private val shipped = File("../../ml/models/model_config.json")

    @Test fun phoneFeaturesMatchTrainingFeatures() {
        val cfg = ModelConfig.parse(shipped.readText())
        val fixture = Json.parseToJsonElement(javaClass.classLoader!!.getResource("model_fixture.json")!!.readText()).jsonObject
        assertEquals(
            "model_config.json changed since the fixture was made: run python ml/tools/gen_model_fixture.py",
            Json.parseToJsonElement(shipped.readText()), fixture["config"],
        )
        val mel = MelSpectrogram(cfg)
        for (case in fixture["cases"]!!.jsonArray) {
            val samples = case.jsonObject["samples"]!!.jsonArray.map { it.jsonPrimitive.float }.toFloatArray()
            assertEquals(cfg.windowSamples, samples.size)
            val expected = case.jsonObject["features"]!!.jsonArray.map { r -> r.jsonArray.map { it.jsonPrimitive.float } }
            val actual = normaliseFeatures(cfg, mel.compute(samples))
            var worst = 0f
            for (m in expected.indices) for (t in expected[m].indices) worst = maxOf(worst, abs(expected[m][t] - actual[m][t]))
            println("${case.jsonObject["name"]}: max |diff| = $worst (standardised units)")
            assertTrue("features differ from training by $worst", worst < 0.01f)
        }
    }

    @Test fun shippedConfigIsComplete() {
        val cfg = ModelConfig.parse(shipped.readText())
        assertTrue("config still has unconfirmed values: ${cfg.unconfirmed}", cfg.unconfirmed.isEmpty())
        assertTrue(cfg.labels.contains("background"))
        assertTrue(cfg.distressLabels.keys.all { it in cfg.labels })
        assertTrue(File(shipped.parentFile, cfg.modelFile).length() > 10_000)
    }
}
