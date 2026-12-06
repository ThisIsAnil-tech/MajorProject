package com.guardiantour.app.eval

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.guardiantour.app.BuildConfig
import com.guardiantour.app.service.MonitorState
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Android side of the field-test log: switch on/off, battery sampling, export. */
object FieldTest {
    private fun logFile(ctx: Context) = File(ctx.filesDir, "fieldlog.jsonl")
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("gt_prefs", Context.MODE_PRIVATE)

    fun isOn(ctx: Context) = prefs(ctx).getBoolean("field_log", false)

    /** Call from Application.onCreate. */
    fun init(ctx: Context) { if (isOn(ctx)) FieldLog.enable(logFile(ctx)) { SystemClock.elapsedRealtime() } }

    fun setOn(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("field_log", on).apply()
        val wm = WorkManager.getInstance(ctx)
        if (on) {
            FieldLog.enable(logFile(ctx)) { SystemClock.elapsedRealtime() }
            FieldLog.log("device", "model" to "${Build.MANUFACTURER} ${Build.MODEL}", "android" to Build.VERSION.SDK_INT,
                "app" to BuildConfig.VERSION_NAME)
            sampleBattery(ctx)
            // samples battery every 15 min even when monitoring is off (the "idle" baseline)
            wm.enqueueUniquePeriodicWork("field-battery", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<BatteryWorker>(15, TimeUnit.MINUTES).build())
        } else {
            FieldLog.log("log_stopped")
            FieldLog.disable()
            wm.cancelUniqueWork("field-battery")
        }
    }

    fun sampleBattery(ctx: Context) {
        if (!FieldLog.enabled) return
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val status = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = (status?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val s = MonitorState.flow.value
        FieldLog.log(
            "battery",
            "pct" to bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            "charging" to plugged,
            "audio" to (s.running && s.audioActive),
            "gps" to (s.running && s.gpsActive),
            "mesh" to s.meshActive,
            "screen_on" to (ctx.getSystemService(android.os.PowerManager::class.java)?.isInteractive ?: false),
        )
    }

    fun lines(ctx: Context): Int = logFile(ctx).takeIf { it.exists() }?.useLines { it.count() } ?: 0

    fun clear(ctx: Context) { logFile(ctx).delete(); File(ctx.filesDir, "fieldlog.jsonl.old").delete() }

    /** Copy the log (both parts) to a shareable file and return a share Intent. */
    fun exportIntent(ctx: Context): Intent? {
        val parts = listOf(File(ctx.filesDir, "fieldlog.jsonl.old"), logFile(ctx)).filter { it.exists() }
        if (parts.isEmpty()) return null
        val dir = File(ctx.cacheDir, "export").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val out = File(dir, "guardiantour-fieldlog-${Build.MODEL.replace(Regex("[^A-Za-z0-9]"), "")}-$stamp.jsonl")
        out.writeText(""); parts.forEach { out.appendText(it.readText()) }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", out)
        return Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

class BatteryWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result { FieldTest.sampleBattery(applicationContext); return Result.success() }
}
