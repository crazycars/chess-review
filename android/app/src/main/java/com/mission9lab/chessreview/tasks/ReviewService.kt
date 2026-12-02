package com.mission9lab.chessreview.tasks

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.TaskStackBuilder
import androidx.core.content.ContextCompat
import com.mission9lab.chessreview.ChessApp
import com.mission9lab.chessreview.MainActivity
import com.mission9lab.chessreview.Prefs
import com.mission9lab.chessreview.R
import com.mission9lab.chessreview.ReviewActivity
import com.mission9lab.chessreview.pipeline.Pipeline
import kotlinx.coroutines.*

/** Started only by a visible user action; never restarts paid requests after process death. */
class ReviewService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotify = 0L
    private var cancelReason = "paused"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun attachBaseContext(newBase: Context) {
        val config = android.content.res.Configuration(newBase.resources.configuration)
        config.setLocale(java.util.Locale.forLanguageTag(Prefs.resolveLanguage(newBase)))
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.review_channel), NotificationManager.IMPORTANCE_LOW),
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DONE, getString(R.string.review_done_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == PAUSE) {
            cancelReason = "paused"
            job?.cancel()
            if (job == null) stopSelf()
            return START_NOT_STICKY
        }
        if (job?.isActive == true) return START_NOT_STICKY
        val task = ReviewTasks.state.value
        if (task == null || intent?.getStringExtra("id") != task.id || !Prefs.canStartReview() || !task.busy) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val notification = notification(getString(R.string.review_background))
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTICE, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(NOTICE, notification)
        } catch (e: Exception) {
            ReviewTasks.update(true) { it.copy(status = "paused", error = "service_start") }
            stopSelf()
            return START_NOT_STICKY
        }
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "$packageName:review",
        ).apply { acquire(31 * 60 * 1000L) }
        job = scope.launch {
            val started = android.os.SystemClock.elapsedRealtime()
            val previousMs = task.elapsedMs
            try {
                if (!ReviewTasks.update(true) { it.copy(status = "running", error = "") }) return@launch
                val result = withTimeout(30 * 60 * 1000L) {
                    Pipeline(this@ReviewService).run(task.pgn, task.color,
                        onStep = { step ->
                            check(ReviewTasks.update { it.copy(step = step) }) { "task_journal_unavailable" }
                            val now = System.currentTimeMillis()
                            if (now - lastNotify > 1500) {
                                lastNotify = now
                                getSystemService(NotificationManager::class.java).notify(NOTICE, notification(step))
                            }
                        },
                        onProgress = { done, total -> check(ReviewTasks.update { it.copy(done = done, total = total) }) { "task_journal_unavailable" } },
                        onThinkDelta = { kind, text -> ReviewTasks.emit(kind, text) },
                        taskId = task.id,
                    )
                }
                ReviewTasks.update(true) {
                    it.copy(status = "succeeded", result = result.html.name, engineOnly = result.engineOnly,
                        error = "", elapsedMs = previousMs + android.os.SystemClock.elapsedRealtime() - started)
                }
                if (!ChessApp.isInForeground) {
                    runCatching { postCompletionNotification(result.html.name) }
                }
            } catch (e: TimeoutCancellationException) {
                ReviewTasks.update(true) { it.copy(status = "paused", error = "timeout") }
            } catch (e: CancellationException) {
                ReviewTasks.update(true) { it.copy(status = "paused", error = cancelReason) }
            } catch (e: Exception) {
                android.util.Log.e("ChessReview", "Review failed: ${e.javaClass.simpleName}")
                ReviewTasks.update(true) { it.copy(status = "failed", error = "review_failed") }
            } finally {
                ReviewTasks.update(true) { it.copy(elapsedMs = previousMs + android.os.SystemClock.elapsedRealtime() - started) }
                runCatching { ReviewTasks.recordOutcome() }
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(text: String): android.app.Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val pause = PendingIntent.getService(this, 1, Intent(this, ReviewService::class.java).setAction(PAUSE), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_library)
            .setContentTitle(getString(R.string.app_name)).setContentText(text).setContentIntent(open)
            .setOngoing(true).setOnlyAlertOnce(true)
            .addAction(0, getString(R.string.pause_review), pause).build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        cancelReason = "timeout"
        job?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releaseWakeLock() { wakeLock?.let { if (it.isHeld) it.release() }; wakeLock = null }
    override fun onDestroy() { scope.cancel(); releaseWakeLock(); super.onDestroy() }

    private fun postCompletionNotification(gameHtmlName: String) {
        val reviewIntent = Intent(this, ReviewActivity::class.java)
            .putExtra(ReviewActivity.EXTRA_GAME_HTML, gameHtmlName)
        val pending = TaskStackBuilder.create(this)
            .addNextIntent(Intent(this, MainActivity::class.java))
            .addNextIntent(reviewIntent)
            .getPendingIntent(2, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val doneNotice = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_library)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.review_done_notify))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTICE_DONE, doneNotice)
    }

    companion object {
        private const val CHANNEL = "review_progress"
        private const val CHANNEL_DONE = "review_done"
        private const val NOTICE = 41
        private const val NOTICE_DONE = 42
        private const val PAUSE = "pause"
        fun start(context: Context, task: ReviewTask) {
            if (!ReviewTasks.update(true) { it.copy(status = "queued", error = "") }) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, ReviewService::class.java).putExtra("id", task.id))
            } catch (e: Exception) {
                ReviewTasks.update(true) { it.copy(status = "paused", error = "service_start") }
            }
        }
        fun pause(context: Context) { context.startService(Intent(context, ReviewService::class.java).setAction(PAUSE)) }
    }
}
