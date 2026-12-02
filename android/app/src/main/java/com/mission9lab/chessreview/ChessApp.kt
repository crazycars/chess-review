package com.mission9lab.chessreview

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.util.concurrent.atomic.AtomicInteger

class ChessApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.init(this)
        Prefs.init(this)
        com.mission9lab.chessreview.tasks.ReviewTasks.init(this)
        Prefs.applyAppLocale()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedCount.incrementAndGet()
            }
            override fun onActivityStopped(activity: Activity) {
                startedCount.decrementAndGet()
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        if (!Python.isStarted()) {
            Python.start(AndroidPlatform(this))
        }
    }

    companion object {
        private val startedCount = AtomicInteger(0)
        val isInForeground: Boolean
            get() = startedCount.get() > 0
    }
}
