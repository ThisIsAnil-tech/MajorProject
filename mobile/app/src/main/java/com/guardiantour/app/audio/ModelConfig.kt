package com.guardiantour.app.audio

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Mirror of ml/models/model_config.json — the preprocessing contract between training and the app. */
@Serializable
data class ModelConfig(
    @SerialName("model_file") val modelFile: String,
    @SerialName("sample_rate") val sampleRate: Int,
    @SerialName("n_fft") val nFft: Int,
    @SerialName("hop_length") val hopLength: Int,
    @SerialName("n_mels") val nMels: Int,
    @SerialName("n_frames") val nFrames: Int,
    val fmin: Double = 0.0,
    val fmax: Double? = null,
    @SerialName("mel_norm") val melNorm: String? = "slaney",
    @SerialName("mel_htk") val melHtk: Boolean = false,
    val power: Double = 2.0,
    val center: Boolean = true,
    @SerialName("db_ref") val dbRef: String = "max",
    @SerialName("top_db") val topDb: Double? = 80.0,
    val normalization: String = "none",
    val labels: List<String>,
    @SerialName("distress_labels") val distressLabels: Map<String, String>,
    val unconfirmed: List<String> = emptyList(),
    /**
     * Loudness gate. The features are normalised per window, so the model cannot tell
     * a quiet room from a loud sound: a faint fan or charger whine looks like a scream.
     * Windows whose loudest 100 ms stays below this level (dBFS) are treated as
     * background without running the model. null turns the gate off.
     */
    @SerialName("min_level_dbfs") val minLevelDbfs: Double? = DEFAULT_MIN_LEVEL_DBFS,
) {
    /** Number of audio samples that produce exactly [nFrames] frames. */
    val windowSamples: Int get() = if (center) (nFrames - 1) * hopLength else (nFrames - 1) * hopLength + nFft

    companion object {
        const val DEFAULT_MIN_LEVEL_DBFS = -50.0
        private val json = Json { ignoreUnknownKeys = true }
        fun parse(text: String): ModelConfig = json.decodeFromString(serializer(), text)
    }
}
