package com.ucom.smartlink.car.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val cfg = AppRuntime.settings(context).currentConfig()
        val active = cfg.activeProfile()
        if (cfg.serviceKeepRunning && active.isLoggedIn && active.hasValidEndpointAndAccount()) {
            ServiceWatchdogWorker.schedule(context)
            runCatching {
                ServiceWatchdogWorker.startBridgeService(context)
            }
        }
    }
}
