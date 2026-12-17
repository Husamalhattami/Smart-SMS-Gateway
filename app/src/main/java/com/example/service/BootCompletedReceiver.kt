package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.OtpGatewayApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != "android.intent.action.QUICKBOOT_POWERON"
        ) {
            return
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as? OtpGatewayApp ?: return@launch
                val config = app.preferences.configFlow.first()
                if (config.gatewayEnabled && config.autoStartOnBoot) {
                    GatewayWatchdogJobService.schedule(context)
                    runCatching {
                        OtpGatewayService.start(context)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
