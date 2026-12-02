package com.ucom.smartlink.user

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.ucom.smartlink.user.service.UserSessionManager

class UserApplication : Application() {
    val sessionManager: UserSessionManager by lazy { UserSessionManager(this) }
    private var startedActivityCount = 0
    val isAppInForeground: Boolean
        get() = startedActivityCount > 0

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

            override fun onActivityStarted(activity: Activity) {
                val prev = startedActivityCount
                startedActivityCount++
                if (prev == 0) {
                    sessionManager.onForegroundChanged(true)
                }
            }

            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit

            override fun onActivityStopped(activity: Activity) {
                if (activity.isChangingConfigurations) return
                startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
                if (startedActivityCount == 0) {
                    sessionManager.onForegroundChanged(false)
                }
            }

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
