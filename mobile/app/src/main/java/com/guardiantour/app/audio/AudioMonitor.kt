package com.guardiantour.app.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Continuously records from the microphone and classifies the most recent window
 * once per [strideMs] (paper: 1 Hz window rate). Audio stays in memory only:
 * nothing is written to storage or sent anywhere.
 */
class AudioMonitor(
    private val classifier: DistressClassifier,
    /** levelDb is the window's loudest 100 ms in dBFS; gated is true when the model was skipped as too quiet. */
    private val onResult: (probs: FloatArray, inferenceMs: Long, levelDb: Double, gated: Boolean) -> Unit,
    private val strideMs: Long = 1000,
) {
    private val cfg = classifier.config
    private val mel = MelSpectrogram(cfg)
    private var job: Job? = null
    /** What a gated (too quiet) window reports: all background. */
    private val quiet = FloatArray(cfg.labels.size).also { p ->
        val bg = cfg.labels.indexOf("background")
        if (bg >= 0) p[bg] = 1f
    }

    @SuppressLint("MissingPermission")
    private fun openRecorder(source: Int, minBuf: Int): AudioRecord? = try {
        val r = AudioRecord(source, cfg.sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, cfg.sampleRate))
        if (r.state == AudioRecord.STATE_INITIALIZED) r else { r.release(); null }
    } catch (e: Exception) {
        Log.w("AudioMonitor", "audio source $source unavailable", e); null
    }

    @SuppressLint("MissingPermission") // caller checks RECORD_AUDIO
    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.Default) {
            val minBuf = AudioRecord.getMinBufferSize(cfg.sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            require(minBuf > 0) { "Sample rate ${cfg.sampleRate} Hz is not supported by this device" }
            // VOICE_RECOGNITION has automatic gain control off on most phones, so a quiet
            // room stays quiet (MIC may boost its noise) and levels match the training clips.
            val rec = openRecorder(MediaRecorder.AudioSource.VOICE_RECOGNITION, minBuf)
                ?: openRecorder(MediaRecorder.AudioSource.MIC, minBuf)
            checkNotNull(rec) { "Microphone could not be opened" }
            val win = cfg.windowSamples
            val ring = FloatArray(win)
            var filled = 0
            val chunk = ShortArray(cfg.sampleRate / 10) // 100 ms reads
            var nextAt = SystemClock.elapsedRealtime() + strideMs
            rec.startRecording()
            try {
                while (isActive) {
                    val n = rec.read(chunk, 0, chunk.size)
                    if (n <= 0) continue
                    // slide the ring buffer left by n and append
                    if (n >= win) {
                        for (i in 0 until win) ring[i] = chunk[n - win + i] / 32768f
                    } else {
                        System.arraycopy(ring, n, ring, 0, win - n)
                        for (i in 0 until n) ring[win - n + i] = chunk[i] / 32768f
                    }
                    filled = minOf(win, filled + n)
                    val now = SystemClock.elapsedRealtime()
                    if (filled == win && now >= nextAt) {
                        nextAt = now + strideMs
                        val t0 = SystemClock.elapsedRealtime()
                        val samples = ring.copyOf()
                        val level = peakLevelDbfs(samples, cfg.sampleRate)
                        val gate = cfg.minLevelDbfs
                        if (gate != null && level < gate) {
                            onResult(quiet, 0, level, true)
                        } else {
                            val probs = classifier.classify(mel.compute(samples))
                            onResult(probs, SystemClock.elapsedRealtime() - t0, level, false)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("AudioMonitor", "audio loop stopped", e)
            } finally {
                rec.stop(); rec.release()
            }
        }
    }

    fun stop() { job?.cancel(); job = null }
}
