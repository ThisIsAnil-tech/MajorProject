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
