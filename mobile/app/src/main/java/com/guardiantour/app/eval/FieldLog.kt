package com.guardiantour.app.eval

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * Field-test log for real-device evaluation (docs/evaluation.md). One JSON object per
 * line: {"t": wall ms, "m": monotonic ms since boot, "k": kind, ...fields}.
 * Off by default; when off (and in JVM tests) logging costs nothing.
 * Contains no audio, only timings, tiers, battery levels and SOS ids.
 */
object FieldLog {
    @Volatile private var file: File? = null
    @Volatile private var monotonic: () -> Long = System::nanoTime.let { f -> { f() / 1_000_000 } }
    private const val MAX_BYTES = 10L * 1024 * 1024

    val enabled get() = file != null

    fun enable(target: File, clock: () -> Long) { monotonic = clock; file = target }
    fun disable() { file = null }

    fun log(kind: String, vararg fields: Pair<String, Any?>) {
        val f = file ?: return
        val line = buildJsonObject {
            put("t", System.currentTimeMillis())
            put("m", monotonic())
            put("k", kind)
            for ((k, v) in fields) when (v) {
                null -> put(k, kotlinx.serialization.json.JsonNull)
                is Number -> put(k, JsonPrimitive(v))
                is Boolean -> put(k, v)
                else -> put(k, v.toString())
            }
        }.toString()
        synchronized(this) {
            runCatching {
                if (f.length() > MAX_BYTES) f.renameTo(File(f.parentFile, f.name + ".old"))
                f.appendText(line + "\n")
            }
        }
    }
}
