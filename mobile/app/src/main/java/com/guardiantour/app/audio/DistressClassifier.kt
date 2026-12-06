package com.guardiantour.app.audio

import android.content.Context
import com.guardiantour.app.detection.DecisionEngine
import com.guardiantour.app.protocol.Trigger
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.random.Random

/**
 * Runs the bundled .tflite distress model.
 *
 * Before it is used, [selfTest] checks that the model matches model_config.json
 * and that its output actually depends on its input. A model that gives the same
 * answer for everything (like a collapsed training run) is refused, so the app
 * never pretends to listen when it cannot detect anything.
 */
class DistressClassifier private constructor(
    private val interpreter: Interpreter,
    val config: ModelConfig,
) : AutoCloseable {

    sealed interface Status {
        data object Ok : Status
        data class Invalid(val reason: String) : Status
    }

    private val input = ByteBuffer.allocateDirect(4 * config.nMels * config.nFrames).order(ByteOrder.nativeOrder())
    private val output = Array(1) { FloatArray(config.labels.size) }

    /** Classify one log-Mel window ([nMels][nFrames] dB). Returns class probabilities. */
    @Synchronized
    fun classify(db: Array<FloatArray>): FloatArray {
        val norm = normalise(db)
        input.rewind()
        for (m in 0 until config.nMels) for (t in 0 until config.nFrames) input.putFloat(norm[m][t])
        input.rewind()
        interpreter.run(input, output)
        return output[0].copyOf()
    }

    /** Collapse class probabilities into what the decision engine needs. */
    fun toWindowResult(probs: FloatArray): DecisionEngine.WindowResult {
        var best = 0f
        var label: Trigger? = null
        for ((name, triggerName) in config.distressLabels) {
            val idx = config.labels.indexOf(name)
            if (idx >= 0 && probs[idx] > best) { best = probs[idx]; label = Trigger.valueOf(triggerName) }
        }
        return DecisionEngine.WindowResult(best, label)
    }

    private fun normalise(db: Array<FloatArray>): Array<FloatArray> = when (config.normalization) {
        "standardize" -> {
            var sum = 0.0; var sq = 0.0; val n = config.nMels * config.nFrames
            for (r in db) for (v in r) { sum += v; sq += v * v }
            val mean = sum / n; val std = kotlin.math.sqrt(maxOf(0.0, sq / n - mean * mean)) + 1e-6
            Array(db.size) { m -> FloatArray(db[m].size) { t -> ((db[m][t] - mean) / std).toFloat() } }
        }
        "minmax" -> {
            var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
            for (r in db) for (v in r) { lo = minOf(lo, v); hi = maxOf(hi, v) }
            val span = (hi - lo) + 1e-6f
            Array(db.size) { m -> FloatArray(db[m].size) { t -> (db[m][t] - lo) / span } }
        }
        else -> db
    }

    fun selfTest(): Status {
        val inShape = interpreter.getInputTensor(0).shape()
        val outShape = interpreter.getOutputTensor(0).shape()
        val expected = intArrayOf(1, config.nMels, config.nFrames, 1)
        if (!inShape.contentEquals(expected)) {
            return Status.Invalid("Model input ${inShape.contentToString()} does not match config ${expected.contentToString()}")
        }
        if (outShape.last() != config.labels.size) {
            return Status.Invalid("Model has ${outShape.last()} outputs but config lists ${config.labels.size} labels")
        }
        val rnd = Random(7)
        val probes = listOf(
            Array(config.nMels) { FloatArray(config.nFrames) { -80f } },
            Array(config.nMels) { FloatArray(config.nFrames) { rnd.nextFloat() * -80f } },
            Array(config.nMels) { m -> FloatArray(config.nFrames) { t -> if ((m + t) % 7 == 0) 0f else -60f } },
        )
        val outs = probes.map { classify(it) }
        var spread = 0f
        for (k in config.labels.indices) spread = maxOf(spread, outs.maxOf { it[k] } - outs.minOf { it[k] })
        if (spread < MIN_SPREAD) {
            return Status.Invalid("Model output does not depend on its input (spread ${"%.4f".format(spread)}). Retrain the model.")
        }
        return Status.Ok
    }

    override fun close() = interpreter.close()

    companion object {
        const val MIN_SPREAD = 0.05f
        const val CONFIG_ASSET = "model_config.json"

        fun load(context: Context): Pair<DistressClassifier?, Status> = try {
            val cfg = ModelConfig.parse(context.assets.open(CONFIG_ASSET).bufferedReader().readText())
            val fd = context.assets.openFd(cfg.modelFile)
            val buf: MappedByteBuffer = FileInputStream(fd.fileDescriptor).channel
                .map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            val interp = Interpreter(buf, Interpreter.Options().setNumThreads(4))
            val c = DistressClassifier(interp, cfg)
            val status = c.selfTest()
            if (status is Status.Ok) c to status else { c.close(); null to status }
        } catch (e: Exception) {
            null to Status.Invalid("Could not load audio model: ${e.message}")
        }
    }
}
