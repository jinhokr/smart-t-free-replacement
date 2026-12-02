package com.ucom.smartlink.car.service

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Periodic WorkManager survival watchdog: checks every 15 minutes whether the user intends
 * the Car bridge service to keep running and restarts it if the OS killed it cleanly.
 */
class ServiceWatchdogWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val repo = AppRuntime.settings(applicationContext)
        val cfg = repo.currentConfig()
        val active = cfg.activeProfile()
        if (cfg.serviceKeepRunning && active.isLoggedIn && active.hasValidEndpointAndAccount()) {
            if (!CarBridgeForegroundService.isRunning) {
                AppRuntime.logger(applicationContext)
                    .w("WATCHDOG", "서비스 재시작 감지 -> Foreground Service 복구 실행")
                startBridgeService(applicationContext)
            }
        }
        return Result.success()
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "smartlink_car_watchdog"

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<ServiceWatchdogWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK_NAME)
        }

        fun startBridgeService(context: Context) {
            val intent = Intent(context, CarBridgeForegroundService::class.java).apply {
                action = CarBridgeForegroundService.ACTION_START_OR_SYNC
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
