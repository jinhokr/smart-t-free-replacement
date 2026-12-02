package com.ucom.smartlink.user.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.widget.RemoteViews
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ucom.smartlink.user.R
import com.ucom.smartlink.user.UserApplication
import com.ucom.smartlink.user.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Optional persistent notification bar with minimal UI:
 * no timestamps or verbose status prose, only clean quick buttons: [ 잠금 ] [ 열림 ] [ 시동 ].
 */
class UserKeepAliveService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Smart User", "서버 연결 대기"))

        val app = application as UserApplication
        val session = app.sessionManager
        serviceScope.launch {
            session.stage.collect { stage ->
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(NOTIFICATION_ID, buildNotification("Smart User", stage.label))
            }
        }
        serviceScope.launch {
            session.toastEvent.collect { ev ->
                if (!app.isAppInForeground) {
                    Toast.makeText(this@UserKeepAliveService, ev.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val session = (application as UserApplication).sessionManager
        when (intent?.action) {
            ACTION_LOCK -> session.sendControl("CAR_DOORLOCK", "O", "문 잠금")
            ACTION_UNLOCK -> session.sendControl("CAR_DOORLOCK", "F", "문 열림")
            ACTION_START -> session.sendControl("CAR_REMOTESTARTUP", "O", "시동 켜기")
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun buildNotification(title: String, subtitle: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val lockPending = actionPendingIntent(1, ACTION_LOCK)
        val unlockPending = actionPendingIntent(2, ACTION_UNLOCK)
        val startPending = actionPendingIntent(3, ACTION_START)

        val remoteViews = RemoteViews(packageName, R.layout.view_notification_controls).apply {
            setTextViewText(R.id.tvNotiTitle, title)
            setTextViewText(R.id.tvNotiSubtitle, subtitle)
            setOnClickPendingIntent(R.id.btnNotiLock, lockPending)
            setOnClickPendingIntent(R.id.btnNotiUnlock, unlockPending)
            setOnClickPendingIntent(R.id.btnNotiStart, startPending)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_link_status)
            .setColor(ContextCompat.getColor(this, R.color.sl_accent))
            .setContentTitle(title)
            .setContentText(subtitle)
            .setShowWhen(false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCustomContentView(remoteViews)
            .setCustomBigContentView(remoteViews)
            .setContentIntent(openIntent)
            .build()
    }

    private fun actionPendingIntent(reqCode: Int, action: String): PendingIntent {
        val intent = Intent(this, UserKeepAliveService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_ID) }
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Smart User 상단 제어바",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "상단 알림바 퀵 제어 (잠금/열림/시동)"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    companion object {
        private const val LEGACY_CHANNEL_ID = "smart_user_persistent"
        private const val CHANNEL_ID = "smart_user_persistent_v2"
        private const val NOTIFICATION_ID = 2001
        private const val ACTION_LOCK = "com.ucom.smartlink.user.ACTION_LOCK"
        private const val ACTION_UNLOCK = "com.ucom.smartlink.user.ACTION_UNLOCK"
        private const val ACTION_START = "com.ucom.smartlink.user.ACTION_START"
        private const val ACTION_STOP = "com.ucom.smartlink.user.ACTION_STOP"

        fun start(context: Context) {
            val intent = Intent(context, UserKeepAliveService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, UserKeepAliveService::class.java))
        }
    }
}
