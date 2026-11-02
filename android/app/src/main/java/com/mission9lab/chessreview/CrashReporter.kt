package com.mission9lab.chessreview

import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Local diagnostics only; exception messages can contain provider data and are not stored. */
object CrashReporter {
    private val installed = AtomicBoolean(false)
    fun init(context: Context) {
        if (!installed.compareAndSet(false, true)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val file = File(context.filesDir, "diagnostics/last-crash.txt")
                file.parentFile?.mkdirs()
                file.writeText("version=${BuildConfig.VERSION_NAME}\ntype=${error.javaClass.simpleName}\n" +
                    error.stackTrace.take(30).joinToString("\n"))
            }
            previous?.uncaughtException(thread, error)
        }
    }
    fun captureNonFatal(error: Throwable, context: String? = null) {
        android.util.Log.e("ChessReview", "Nonfatal: ${error.javaClass.simpleName}")
    }
}
