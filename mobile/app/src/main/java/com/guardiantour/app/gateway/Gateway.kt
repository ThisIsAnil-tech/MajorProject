package com.guardiantour.app.gateway

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.guardiantour.app.GuardianApp
import com.guardiantour.app.data.ApiClient
import com.guardiantour.app.protocol.SosCodec
import kotlinx.serialization.Serializable
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * SMS gateway mode (Tier 2 receiver). A spare Android phone with a SIM runs the app with
 * gateway mode on; its number is SMS_GATEWAY_NUMBER on the server. Every SOS SMS it
 * receives is queued on disk and forwarded to POST /api/v1/sms/inbound.
 */
object GatewayFilter {
    /** Returns the SOS text if this SMS is a protocol-v1 SOS, else null. */
    fun extractSos(body: String): String? = body.trim().takeIf { it.startsWith(SosCodec.MAGIC + ";") }
}

class GatewayQueue(dir: File) {
    private val root = File(dir, "gateway").apply { mkdirs() }

    @Serializable
    data class Item(val id: String, val from: String, val body: String, val receivedAt: Long)

    @Synchronized fun add(from: String, body: String) {
        val item = Item(UUID.randomUUID().toString(), from, body, System.currentTimeMillis())
        File(root, "${item.id}.json").writeText(ApiClient.json.encodeToString(Item.serializer(), item))
    }

    @Synchronized fun all(): List<Item> = (root.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray())
        .mapNotNull { runCatching { ApiClient.json.decodeFromString(Item.serializer(), it.readText()) }.getOrNull() }
        .sortedBy { it.receivedAt }

    @Synchronized fun remove(id: String) { File(root, "$id.json").delete() }
}

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val c = (context.applicationContext as GuardianApp).container
        if (!c.session.gatewayMode) return
        // Multi-part messages arrive as several PDUs from the same sender: join them.
        val bySender = Telephony.Sms.Intents.getMessagesFromIntent(intent)
            .groupBy { it.originatingAddress ?: "unknown" }
            .mapValues { (_, parts) -> parts.joinToString("") { it.messageBody ?: "" } }
        var queued = false
        for ((from, body) in bySender) {
            GatewayFilter.extractSos(body)?.let { c.gatewayQueue.add(from, it); queued = true }
        }
        if (queued) GatewayForwardWorker.enqueue(context)
    }
}

class GatewayForwardWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as GuardianApp).container
        val token = c.session.gatewayToken ?: run { c.session.gatewayStatus = "Gateway token not set"; return Result.failure() }
        var retry = false
        for (item in c.gatewayQueue.all()) {
            val code = runCatching { c.api.forwardSms(item.from, item.body, token) }.getOrElse { -1 }
            val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())
            when {
                code in 200..299 -> { c.gatewayQueue.remove(item.id); c.session.gatewayStatus = "$time: forwarded SOS from ${item.from}" }
                code == 401 && isGatewayAuthError(c, token) -> { c.session.gatewayStatus = "$time: server refused the gateway token"; retry = true; break }
                code == 401 || code == 422 -> { c.gatewayQueue.remove(item.id); c.session.gatewayStatus = "$time: server rejected an SOS SMS ($code)" }
                else -> { retry = true; c.session.gatewayStatus = "$time: will retry forwarding (${if (code < 0) "no network" else "HTTP $code"})" }
            }
        }
        return if (retry) Result.retry() else Result.success()
    }

    /** 401 means either a bad gateway token (fix settings, keep the SMS) or a bad SOS signature (drop it). */
    private suspend fun isGatewayAuthError(c: com.guardiantour.app.AppContainer, token: String): Boolean =
        runCatching { c.api.forwardSms("probe", "not-an-sos", token) }.getOrNull() == 401

    companion object {
        fun enqueue(context: Context) {
            val req = OneTimeWorkRequestBuilder<GatewayForwardWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("gateway-forward", ExistingWorkPolicy.APPEND_OR_REPLACE, req)
        }
    }
}
