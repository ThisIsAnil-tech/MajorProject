package com.guardiantour.app.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.guardiantour.app.MainActivity
import com.guardiantour.app.R
import com.guardiantour.app.protocol.Trigger

object Notifications {
    const val CH_MONITOR = "monitoring"
    const val CH_ALERT = "sos_alert"
    const val ID_MONITOR = 1
    private const val ID_COUNTDOWN = 2
    private const val ID_SENT = 3
    const val ACTION_CANCEL_SOS = "com.guardiantour.app.CANCEL_SOS"

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_MONITOR, "Safety monitoring", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERT, "SOS alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true); vibrationPattern = longArrayOf(0, 400, 200, 400)
            },
        )
    }

    private fun openApp(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun monitoring(ctx: Context, text: String) = NotificationCompat.Builder(ctx, CH_MONITOR)
        .setSmallIcon(R.drawable.ic_shield)
        .setContentTitle("GuardianTour is protecting you")
        .setContentText(text)
        .setOngoing(true)
        .setContentIntent(openApp(ctx))
        .build()

    private fun canPost(ctx: Context) = ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED || android.os.Build.VERSION.SDK_INT < 33

    fun showCountdown(ctx: Context, trigger: Trigger, seconds: Int) {
        if (!canPost(ctx)) return
        val cancel = PendingIntent.getBroadcast(
            ctx, 1, Intent(ctx, CancelReceiver::class.java).setAction(ACTION_CANCEL_SOS), PendingIntent.FLAG_IMMUTABLE,
        )
        val what = when (trigger) {
            Trigger.SCREAM -> "Scream detected"
            Trigger.GLASS_BREAK -> "Glass breaking detected"
            Trigger.GPS_STOPPAGE -> "You have not moved for a long time"
            Trigger.MANUAL -> "SOS"
        }
        val n = NotificationCompat.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle("$what — sending SOS in $seconds s")
            .setContentText("Tap \"I'm OK\" if this is a false alarm.")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOnlyAlertOnce(seconds != SosCountdownStart)
            .setFullScreenIntent(openApp(ctx), true)
            .addAction(0, "I'm OK — cancel", cancel)
            .setOngoing(true)
            .build()
        @Suppress("MissingPermission")
        NotificationManagerCompat.from(ctx).notify(ID_COUNTDOWN, n)
    }

    private const val SosCountdownStart = com.guardiantour.app.sos.SosManager.AUTO_COUNTDOWN_S

    fun cancelCountdown(ctx: Context) = NotificationManagerCompat.from(ctx).cancel(ID_COUNTDOWN)

    fun showSent(ctx: Context, trigger: Trigger) {
        if (!canPost(ctx)) return
        val n = NotificationCompat.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle("SOS sent (${trigger.name.lowercase().replace('_', ' ')})")
            .setContentText("Your emergency contacts and responders are being alerted. Open the app if you are safe.")
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .build()
        @Suppress("MissingPermission")
        NotificationManagerCompat.from(ctx).notify(ID_SENT, n)
    }
}
