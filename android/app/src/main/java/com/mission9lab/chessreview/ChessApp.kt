package com.mission9lab.chessreview

import android.app.Application
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform

class ChessApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.init(this)
        Prefs.init(this)
        com.mission9lab.chessreview.tasks.ReviewTasks.init(this)
        Prefs.applyAppLocale()
        if (!Python.isStarted()) {
            Python.start(AndroidPlatform(this))
        }
    }
}
