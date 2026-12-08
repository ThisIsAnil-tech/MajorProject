package com.guardiantour.app.audio

/** Per-window normalisation named in model_config.json; must match the training code. */
fun normaliseFeatures(config: ModelConfig, db: Array<FloatArray>): Array<FloatArray> = when (config.normalization) {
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

/**
 * Level of the loudest [blockMs] block of [samples] (floats in [-1, 1]), in dBFS.
 * Used for the loudness gate (model_config.json "min_level_dbfs"). A quiet room is
 * usually far below the default gate; check real levels in the field log ("level_dbfs").
 */
fun peakLevelDbfs(samples: FloatArray, sampleRate: Int, blockMs: Int = 100): Double {
    val block = maxOf(1, sampleRate * blockMs / 1000)
    var best = 0.0
    var i = 0
    while (i < samples.size) {
        val end = minOf(samples.size, i + block)
        var sq = 0.0
        for (k in i until end) sq += samples[k].toDouble() * samples[k]
        best = maxOf(best, sq / (end - i))
        i = end
    }
    return 10.0 * kotlin.math.log10(maxOf(best, 1e-12))
}
