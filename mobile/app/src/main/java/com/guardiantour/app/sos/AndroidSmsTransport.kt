package com.guardiantour.app.sos

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Sends an SMS and waits for the radio's "sent" result. */
class AndroidSmsTransport(private val context: Context) : SmsTransport {
    companion object {
        internal val waiting = ConcurrentHashMap<Int, CompletableDeferred<Int>>()
        private val nextId = AtomicInteger(1000)
        const val EXTRA_ID = "sms_request_id"
        private const val RESULT_ERROR_LIMIT_EXCEEDED = 5 // SmsManager constant (API 30+)
    }

    override suspend fun send(to: String, body: String): SmsResult {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            return SmsResult.NO_PERMISSION
        }
        val sms = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
        val id = nextId.incrementAndGet()
        val done = CompletableDeferred<Int>()
        waiting[id] = done
        val sent = PendingIntent.getBroadcast(
            context, id, Intent(context, SmsSentReceiver::class.java).putExtra(EXTRA_ID, id), PendingIntent.FLAG_IMMUTABLE,
        )
        return try {
            sms.sendTextMessage(to, null, body, sent, null)
            when (withTimeoutOrNull(30_000) { done.await() }) {
                Activity.RESULT_OK -> SmsResult.OK
                SmsManager.RESULT_ERROR_NO_SERVICE, SmsManager.RESULT_ERROR_RADIO_OFF -> SmsResult.NO_SERVICE
                RESULT_ERROR_LIMIT_EXCEEDED -> SmsResult.RATE_LIMITED
                else -> SmsResult.FAILED
            }
        } catch (e: Exception) {
            SmsResult.FAILED
        } finally {
            waiting.remove(id)
        }
    }
}

class SmsSentReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(AndroidSmsTransport.EXTRA_ID, -1)
        AndroidSmsTransport.waiting[id]?.complete(resultCode)
    }
}
