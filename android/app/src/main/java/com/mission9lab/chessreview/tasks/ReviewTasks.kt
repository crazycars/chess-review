package com.mission9lab.chessreview.tasks

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import com.mission9lab.chessreview.pipeline.Pipeline
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** One durable, user-initiated task. Credentials and server responses never enter this journal. */
data class ReviewTask(
    val id: String, val pgn: String, val color: String,
    val status: String = "queued", val step: String = "", val done: Int = 0, val total: Int = 0,
    val error: String = "", val result: String = "", val engineOnly: Boolean = false,
    val created: Long = System.currentTimeMillis(), val elapsedMs: Long = 0,
    val opened: Boolean = false,
) {
    val busy get() = status == "queued" || status == "running"
    val resumable get() = status == "paused" || status == "failed"
    fun json() = JSONObject().put("id", id).put("pgn", pgn).put("color", color)
        .put("status", status).put("step", step).put("done", done).put("total", total)
        .put("error", error).put("result", result).put("engineOnly", engineOnly)
        .put("created", created).put("elapsedMs", elapsedMs).put("opened", opened)

    companion object {
        const val MAX_PGN_CHARS = 256 * 1024
        fun read(o: JSONObject) = ReviewTask(
            o.getString("id"), o.getString("pgn"), o.getString("color"),
            o.optString("status", "paused"), o.optString("step"), o.optInt("done"), o.optInt("total"),
            o.optString("error"), o.optString("result"), o.optBoolean("engineOnly"),
            o.optLong("created"), o.optLong("elapsedMs"), o.optBoolean("opened"),
        )
    }
}

object ReviewTasks {
    private lateinit var app: Context
    private val mutable = MutableStateFlow<ReviewTask?>(null)
    val state = mutable.asStateFlow()
    private val deltas = MutableSharedFlow<Pair<Pipeline.ThinkKind, String>>(
        extraBufferCapacity = 128, onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events = deltas.asSharedFlow()
    private var lastFlush = 0L
    private fun journal() = AtomicFile(File(app.filesDir, "tasks/current.json"))

    @Synchronized fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        val restored = runCatching { ReviewTask.read(JSONObject(journal().openRead().bufferedReader().use { it.readText() })) }.getOrNull()
        mutable.value = restored?.let { if (it.busy) it.copy(status = "paused", error = "interrupted") else it }
        persist()
    }

    @Synchronized fun create(pgn: String, color: String): ReviewTask {
        check(mutable.value?.busy != true)
        require(pgn.isNotBlank() && pgn.length <= ReviewTask.MAX_PGN_CHARS)
        require(color == "white" || color == "black")
        val task = ReviewTask(UUID.randomUUID().toString(), pgn, color)
        mutable.value = task
        persist()
        return task
    }

    @Synchronized fun update(force: Boolean = false, change: (ReviewTask) -> ReviewTask): Boolean {
        val old = mutable.value ?: return false
        val next = change(old)
        mutable.value = next
        if (force || old.status != next.status || System.currentTimeMillis() - lastFlush > 2000) return persist()
        return true
    }

    fun emit(kind: Pipeline.ThinkKind, text: String) { deltas.tryEmit(kind to text) }

    @Synchronized private fun persist(): Boolean {
        val task = mutable.value ?: return true
        val file = journal()
        var out: java.io.FileOutputStream? = null
        try {
            file.baseFile.parentFile?.mkdirs()
            out = file.startWrite()
            out.write(task.json().toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
            lastFlush = System.currentTimeMillis()
            return true
        } catch (e: Exception) {
            runCatching { out?.let { file.failWrite(it) } }
            // A full/unwritable filesystem must not crash Application startup or skip service cleanup.
            mutable.value = task.copy(status = "failed", error = "storage_error")
            return false
        }
    }

    @Synchronized fun clear() {
        check(mutable.value?.busy != true)
        journal().delete()
        mutable.value = null
    }

    @Synchronized fun recordOutcome() {
        val task = mutable.value ?: return
        // Deliberate allow-list: no PGN, player, endpoint, model output, identifiers or API key.
        val entry = JSONObject().put("status", task.status).put("elapsed_ms", task.elapsedMs)
            .put("engine_only", task.engineOnly).put("error_code", task.error)
            .put("time", System.currentTimeMillis()).toString()
        val file = File(app.filesDir, "diagnostics/outcomes.jsonl")
        file.parentFile?.mkdirs()
        val lines = if (file.isFile) file.readLines().takeLast(99) else emptyList()
        file.writeText((lines + entry).joinToString("\n", postfix = "\n"))
    }
}
