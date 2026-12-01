package com.inflow.premium

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.inflow.premium.data.ApiClient
import com.inflow.premium.data.SessionManager
import com.inflow.premium.ui.ImageLoader
import com.inflow.premium.ui.ThemeHelper

class InFlowApp : Application() {
    private var startedActivities = 0

    override fun onCreate() {
        super.onCreate()
        val session = SessionManager(this)
        ThemeHelper.apply(session.themeMode)
        ImageLoader.init(this)

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                if (startedActivities == 0 && !activity.isChangingConfigurations) {
                    // Release idle network sockets promptly when app goes to background
                    ApiClient.evictIdleConnections()
                    ImageLoader.evictIdleConnections()
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle?) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}
