package com.guardiantour.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.guardiantour.app.GuardianApp

/** "I'm OK — cancel" button on the countdown notification. */
class CancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Notifications.ACTION_CANCEL_SOS) {
            (context.applicationContext as GuardianApp).container.sosManager.cancelCountdown()
        }
    }
}
