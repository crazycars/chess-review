package com.mission9lab.chessreview

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import com.mission9lab.chessreview.llm.CoachEndpoint
import com.mission9lab.chessreview.pipeline.Pipeline
import com.mission9lab.chessreview.tasks.ReviewService
import com.mission9lab.chessreview.tasks.ReviewTask
import com.mission9lab.chessreview.tasks.ReviewTasks
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Device tests in the isolated .qa package, using synthetic games and a loopback provider. */
class RcDeviceTests {
    private val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
    private val targetContext get() = instrumentation.targetContext
    private fun runOnMainSync(action: () -> Unit) = instrumentation.runOnMainSync(action)
    private fun startActivitySync(intent: Intent) = instrumentation.startActivitySync(intent)
    private fun sendStatus(code: Int, bundle: Bundle) = instrumentation.sendStatus(code, bundle)
    private val passed = mutableListOf<String>()
    private var mode = "suite"
    @org.junit.Test fun runScenarios() {
        mode = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("scenario") ?: "suite"
        val output = Bundle()
        try {
            check(targetContext.packageName.endsWith(".qa")) { "Tests must use isolated QA package" }
            runOnMainSync {
                Prefs.init(targetContext)
                ReviewTasks.init(targetContext)
                if (!com.chaquo.python.Python.isStarted()) com.chaquo.python.Python.start(com.chaquo.python.android.AndroidPlatform(targetContext))
            }
            Prefs.privacyAck = true; Prefs.onboardingDone = true; Prefs.language = "en"
            Prefs.screenMs = 50; Prefs.refineMs = 100; Prefs.deepThink = false
            Prefs.baseUrl = Prefs.DEFAULT_BASE_URL; Prefs.apiKey = "synthetic-test-key"
            if (mode == "recover") {
                check(ReviewTasks.state.value?.status == "paused") { "Interrupted task did not restore paused" }
                openMain()
                val task = ReviewTasks.state.value!!
                check(task.error == "interrupted")
                runOnMainSync { ReviewService.start(targetContext, task) }
                waitFor { ReviewTasks.state.value?.status == "succeeded" }
                pass("process_death_requires_explicit_resume")
            } else if (mode == "start-kill") {
                Prefs.screenMs = 1500; Prefs.refineMs = 1500; Prefs.forceFallbackCoach = true
                openMain(); createAndStart(sample())
                waitFor { ReviewTasks.state.value?.status == "running" }
                output.putString("stream", "READY_FOR_PROCESS_KILL\n")
                sendStatus(0, output)
                return
            } else {
                openMain()
                check(CoachEndpoint.normalize("https://example.com/v1/chat/completions") == "https://example.com/v1/")
                for (url in listOf("http://example.com", "https://key:secret@example.com", "https://example.com/?key=x", "file:///etc/passwd")) {
                    check(runCatching { CoachEndpoint.normalize(url) }.isFailure) { "Unsafe endpoint accepted" }
                }
                pass("endpoint_validation")
                check(runCatching { ReviewTasks.create("x".repeat(ReviewTask.MAX_PGN_CHARS + 1), "white") }.isFailure)
                pass("bounded_input")

                ReviewTasks.clear()
                val journalFolder = File(targetContext.filesDir, "tasks")
                check(!journalFolder.exists() || journalFolder.deleteRecursively())
                journalFolder.writeText("Simulated unavailable journal directory")
                try {
                    createAndStart(sample())
                    check(ReviewTasks.state.value?.status == "failed")
                    check(ReviewTasks.state.value?.error == "storage_error")
                    check(ReviewTasks.state.value?.busy == false)
                } finally {
                    check(journalFolder.delete())
                    check(journalFolder.mkdirs())
                    ReviewTasks.clear()
                }
                pass("unwritable_journal_is_recoverable")

                Prefs.forceFallbackCoach = true
                createAndStart("This is not a chess game")
                waitFor { ReviewTasks.state.value?.status == "failed" }
                pass("invalid_pgn_is_recoverable")

                Prefs.screenMs = 400; Prefs.refineMs = 500
                openMain(); createAndStart(sample())
                waitFor { ReviewTasks.state.value?.done ?: 0 > 1 }
                runOnMainSync { ReviewService.pause(targetContext) }
                waitFor { ReviewTasks.state.value?.status == "paused" }
                val paused = ReviewTasks.state.value!!
                runOnMainSync { ReviewService.start(targetContext, paused) }
                waitFor { ReviewTasks.state.value?.status == "succeeded" }
                check(ReviewTasks.state.value!!.engineOnly)
                pass("pause_resume_engine_review")

                Prefs.screenMs = 50; Prefs.refineMs = 100
                Prefs.privacyAck = false
                check(Prefs.canStartReview())
                val longPgn = instrumentation.context.assets.open("long-test.pgn").bufferedReader().use { it.readText() }
                openMain()
                runOnMainSync {
                    val longTask = ReviewTasks.create(longPgn, "black")
                    ReviewService.start(targetContext, longTask)
                }
                waitFor { ReviewTasks.state.value?.status == "succeeded" }
                check(ReviewTasks.state.value!!.engineOnly)
                pass("long_black_game_without_cloud_consent")
                Prefs.privacyAck = true

                Prefs.screenMs = 50; Prefs.refineMs = 100; Prefs.forceFallbackCoach = false
                Provider(401).use { server ->
                    Prefs.baseUrl = server.url
                    openMain(); createAndStart(sample())
                    waitFor { ReviewTasks.state.value?.status == "succeeded" }
                    check(ReviewTasks.state.value!!.engineOnly && server.count.get() == 1)
                }
                pass("auth_error_fallback_no_duplicate_request")
                Provider(0).use { server ->
                    Prefs.baseUrl = server.url
                    openMain(); createAndStart(sample())
                    waitFor { ReviewTasks.state.value?.status == "succeeded" }
                    check(ReviewTasks.state.value!!.engineOnly && server.count.get() == 1)
                }
                pass("connection_drop_fallback_no_duplicate_request")

                Provider(200).use { server ->
                    Prefs.baseUrl = server.url
                    openMain(); val task = createAndStart(sample())
                    // Leaving the Activity must not cancel its service.
                    runOnMainSync { targetContext.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    waitFor { ReviewTasks.state.value?.status == "succeeded" }
                    val finished = ReviewTasks.state.value!!
                    check(!finished.engineOnly && server.count.get() == 1)
                    val files = File(targetContext.filesDir, "chess-reviews").listFiles()!!.size
                    val result = runBlocking { Pipeline(targetContext).run(task.pgn, task.color, {}, { _, _ -> }, taskId = task.id) }
                    check(result.html.name == finished.result && !result.engineOnly)
                    check(File(targetContext.filesDir, "chess-reviews").listFiles()!!.size == files)
                    check(server.count.get() == 1)
                    pass("background_cloud_success_and_published_receipt_idempotence")
                }
                val diagnostic = File(targetContext.filesDir, "diagnostics/outcomes.jsonl").readText()
                check(!diagnostic.contains("synthetic-test-key") && !diagnostic.contains("ExampleWhiteB") && !diagnostic.contains("http"))
                pass("diagnostic_data_allowlist")
            }
            File(targetContext.filesDir, "rc-test-result.json").writeText(JSONObject().put("passed", JSONArray(passed)).toString())
            output.putString("stream", "PASS ${passed.size}: ${passed.joinToString()}\n")
            sendStatus(0, output)
        } catch (e: Throwable) {
            output.putString("stream", "FAILED ${e.javaClass.simpleName}: ${e.message}\n${e.stackTrace.take(5).joinToString("\n")}\n")
            sendStatus(0, output)
            throw AssertionError("Device test failed", e)
        }
    }

    private fun sample() = targetContext.assets.open("sample.pgn").bufferedReader().use { it.readText() }
    private fun openMain() {
        runOnMainSync { targetContext.startActivity(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        waitFor {
            var visible = false
            runOnMainSync {
                visible = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).any { !it.isFinishing }
            }
            visible
        }
    }
    private fun createAndStart(pgn: String): ReviewTask {
        var task: ReviewTask? = null
        runOnMainSync { task = ReviewTasks.create(pgn, "white"); ReviewService.start(targetContext, task!!) }
        return task!!
    }
    private fun waitFor(test: () -> Boolean) {
        val end = System.currentTimeMillis() + 90000
        while (!test() && System.currentTimeMillis() < end) Thread.sleep(250)
        check(test()) { "Timeout; state=${ReviewTasks.state.value?.status}, error=${ReviewTasks.state.value?.error}" }
    }
    private fun pass(name: String) { passed += name; sendStatus(0, Bundle().apply { putString("stream", "PASS $name\n") }) }

    private class Provider(private val code: Int) : AutoCloseable {
        private val server = ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${server.localPort}/v1/"
        val count = AtomicInteger()
        private val worker = thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { socket ->
                    socket.soTimeout = 15000
                    val input = socket.getInputStream()
                    val header = StringBuilder()
                    while (!header.endsWith("\r\n\r\n")) {
                        val b = input.read(); if (b < 0) error("eof"); header.append(b.toChar())
                        check(header.length < 16000)
                    }
                    var remaining = Regex("Content-Length: (\\d+)", RegexOption.IGNORE_CASE).find(header)?.groupValues?.get(1)?.toInt() ?: 0
                    val buffer = ByteArray(8192)
                    while (remaining > 0) { val n = input.read(buffer, 0, minOf(buffer.size, remaining)); if (n < 0) error("eof"); remaining -= n }
                    count.incrementAndGet()
                    if (code == 0) return@use
                    val fixture = JSONObject().put("archive_date", "2000-01-02").put("timezone", "Asia/Shanghai")
                        .put("user_color", "white").put("language", "en").put("intro", "Synthetic provider test")
                        .put("overview", JSONArray().put("Test game")).put("strengths", JSONArray().put("Center control"))
                        .put("training", JSONArray()).put("notes_prompt", "Test").put("review_guide", "Practice")
                        .put("ending", "White wins").put("provenance", "Test fixture").put("date_note", "Synthetic game")
                        .put("lessons", JSONArray().put(JSONObject().put("ply", 0).put("actual_plies", 2)
                            .put("tag", "Opening").put("title", "Center").put("summary", "Develop")
                            .put("why", "Open lines").put("fix", "Play e4").put("habit", "Check the center")
                            .put("hint", "Center pawn").put("better", JSONArray().put("e4")).put("positive", true)))
                    val content = if (code == 200) "data: " + JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("content", fixture.toString())))) + "\n\ndata: [DONE]\n\n" else "{}"
                    val bytes = content.toByteArray(Charsets.UTF_8)
                    val response = "HTTP/1.1 $code OK\r\nContent-Type: text/event-stream\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().apply { write(response.toByteArray()); write(bytes); flush() }
                }
            }
        }
        override fun close() { server.close(); worker.join(1000) }
    }
}
