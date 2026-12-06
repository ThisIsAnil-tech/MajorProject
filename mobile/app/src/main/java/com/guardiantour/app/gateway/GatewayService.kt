package com.guardiantour.app.gateway

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.guardiantour.app.GuardianApp
import com.guardiantour.app.R
import com.guardiantour.app.service.Notifications
import com.guardiantour.app.sos.AndroidSmsTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Keeps the gateway phone sending emergency-contact SMS: polls the server every
 * [POLL_MS] and sends what it gets. Runs as a foreground service so Android does not
 * stop it; type remoteMessaging = relaying text messages for another device.
 */
class GatewayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    companion object {
        const val POLL_MS = 15_000L
        private const val ID = 10
        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, GatewayService::class.java))
        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, GatewayService::class.java))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(text: String): Notification = NotificationCompat.Builder(this, Notifications.CH_MONITOR)
        .setSmallIcon(R.drawable.ic_shield)
        .setContentTitle("GuardianTour SMS gateway")
        .setContentText(text)
        .setOngoing(true)
        .build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING else 0
        ServiceCompat.startForeground(this, ID, notification("Waiting for messages"), type)
        val c = (application as GuardianApp).container
        if (!c.session.gatewayMode) { stopSelf(); return START_NOT_STICKY }
        scope.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
        scope.launch {
            val relay = OutboundRelay(
                fetch = { c.api.gatewayOutbound(c.session.gatewayToken ?: "") },
                report = { id, ok, err -> c.api.gatewayReport(id, ok, err, c.session.gatewayToken ?: "") },
                sms = AndroidSmsTransport(applicationContext),
            )
            while (isActive && c.session.gatewayMode) {
                val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())
                when (val o = relay.runOnce()) {
                    is OutboundRelay.Outcome.Done -> if (o.sent + o.failed > 0) {
                        c.session.gatewayStatus = "$time: sent ${o.sent} contact SMS" + if (o.failed > 0) ", ${o.failed} failed" else ""
                    }
                    OutboundRelay.Outcome.BadToken -> c.session.gatewayStatus = "$time: server refused the gateway token"
                    is OutboundRelay.Outcome.Offline -> Unit // keep polling; nothing is lost on the server
                }
                // also retry any received SOS SMS still waiting to be forwarded
                if (c.gatewayQueue.all().isNotEmpty()) GatewayForwardWorker.enqueue(applicationContext)
                delay(POLL_MS)
            }
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
