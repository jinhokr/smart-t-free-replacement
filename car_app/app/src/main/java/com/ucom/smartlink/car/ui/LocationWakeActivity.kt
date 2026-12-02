package com.ucom.smartlink.car.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.lang.ref.WeakReference

/**
 * Ultra-light dark screen-wake helper launched only when "위치 조회 시 화면 잠깐 깨우기"
 * is enabled and background GNSS throttling needs an active screen-on wake.
 * Dismisses itself automatically once the GPS request finishes or after a short timeout.
 */
class LocationWakeActivity : AppCompatActivity() {
    private val autoDismissHandler = Handler(Looper.getMainLooper())
    private val autoDismissRunnable = Runnable {
        if (!isFinishing && !isDestroyed) {
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#111317"))
            setPadding(48, 48, 48, 48)
        }
        val title = TextView(this).apply {
            text = "Smart Car"
            setTextColor(Color.parseColor("#F59E0B"))
            textSize = 18f
            gravity = Gravity.CENTER
        }
        val subtitle = TextView(this).apply {
            text = "위치 확인 중... (완료 후 화면이 자동으로 꺼집니다)"
            setTextColor(Color.parseColor("#D1D5DB"))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, 16, 0, 0)
        }
        root.addView(title)
        root.addView(subtitle)
        setContentView(root)

        activeRef = WeakReference(this)
        autoDismissHandler.postDelayed(autoDismissRunnable, MAX_DISPLAY_MS)
    }

    override fun onDestroy() {
        autoDismissHandler.removeCallbacks(autoDismissRunnable)
        if (activeRef?.get() === this) {
            activeRef = null
        }
        super.onDestroy()
    }

    companion object {
        private const val MAX_DISPLAY_MS = 10_000L

        @Volatile
        private var activeRef: WeakReference<LocationWakeActivity>? = null

        fun launch(context: Context): Boolean {
            return runCatching {
                val intent = Intent(context, LocationWakeActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                }
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        }

        fun finishIfActive() {
            val act = activeRef?.get() ?: return
            Handler(Looper.getMainLooper()).post {
                if (!act.isFinishing && !act.isDestroyed) {
                    act.finish()
                    act.overridePendingTransition(0, 0)
                }
            }
        }
    }
}
