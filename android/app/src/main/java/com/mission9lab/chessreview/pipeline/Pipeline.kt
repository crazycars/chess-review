package com.mission9lab.chessreview.pipeline

import android.content.Context
import android.util.Log
import com.mission9lab.chessreview.BuildConfig
import com.mission9lab.chessreview.Prefs
import com.mission9lab.chessreview.R
import com.mission9lab.chessreview.engine.AnalysisRunner
import com.mission9lab.chessreview.engine.EnginePack
import com.mission9lab.chessreview.engine.UciEngine
import com.mission9lab.chessreview.llm.LlmCoach
import com.mission9lab.chessreview.llm.CoachEndpoint
import com.mission9lab.chessreview.progress.ProgressStore
import com.mission9lab.chessreview.py.PythonBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.util.TimeZone
import java.util.UUID

/**
 * Orchestrates the desktop skill's flow on-device:
 * prepare (python) -> Stockfish screening (kotlin) -> LLM coaching -> build+validate (python)
 * -> archive -> library index.
 *
 * Same PGN+color can resume from a checkpoint (skip engine; continue AI with prior draft / build errors).
 * The resolved coaching/UI language (Prefs) drives the LLM prompt, is force-injected into
 * review.json, and selects the chrome language of the built review and library pages.
 */
class Pipeline(private val context: Context) {
    companion object {
        // A replacement activity must not race the previous run's files/checkpoint.
        private val runMutex = Mutex()
    }

    data class Result(val html: File, val pgn: File, val engineOnly: Boolean = false)

    enum class ThinkKind { STAGE, REASONING, CONTENT }

    suspend fun run(
        pgnText: String,
        userColor: String,
        onStep: (String) -> Unit,
        onProgress: (done: Int, total: Int) -> Unit,
        onThinkDelta: (kind: ThinkKind, text: String) -> Unit = { _, _ -> },
        taskId: String = "legacy",
    ): Result = withContext(Dispatchers.Default) {
        runMutex.lock()
        try {
        val runContext = currentCoroutineContext()
        val templateDir = ensureTemplates()
        val language = Prefs.resolveLanguage(context)

        val fp = Checkpoint.fingerprint(pgnText, userColor) + ":" + taskId + ":" + language + ":" + Prefs.screenMs + ":" + Prefs.refineMs
        val existing = Checkpoint.load(context)
        val resume = existing != null &&
            existing.fingerprint == fp &&
            Checkpoint.canResumeEngine(existing)

        val work: File
        var carryBuildError = ""
        var carryPartialContent = ""
        var carryPartialReasoning = ""

        // Full AI-process transcript kept for later auditing: stage markers, raw reasoning
        // and the raw JSON stream the model produced (so wrong analysis can be traced).
        val transcript = StringBuilder()
        var transcriptKind: ThinkKind? = null
        fun emit(kind: ThinkKind, text: String) {
            runContext.ensureActive()
            if (text.isNotEmpty()) {
                when (kind) {
                    ThinkKind.STAGE -> {
                        transcript.append("\n—— ").append(text).append(" ——\n")
                        transcriptKind = null
                    }
                    ThinkKind.REASONING -> {
                        if (transcriptKind != ThinkKind.REASONING) transcript.append("\n[思考]\n")
                        transcript.append(text)
                        transcriptKind = ThinkKind.REASONING
                    }
                    ThinkKind.CONTENT -> {
                        if (transcriptKind != ThinkKind.CONTENT) transcript.append("\n[撰写]\n")
                        transcript.append(text)
                        transcriptKind = ThinkKind.CONTENT
                    }
                }
            }
            onThinkDelta(kind, text)
        }

        if (resume) {
            work = File(existing!!.workDir)
            val receipt = File(work, "published.json")
            if (receipt.isFile) {
                val saved = JSONObject(receipt.readText())
                val html = File(context.filesDir, "chess-reviews/" + saved.getString("html"))
                val pgn = File(html.parentFile, html.nameWithoutExtension + ".pgn")
                if (html.isFile && pgn.isFile) {
                    PythonBridge.buildLibrary(html.parentFile!!.absolutePath, File(templateDir, "library-template.html").absolutePath, language)
                    return@withContext Result(html, pgn, saved.optBoolean("engineOnly"))
                }
            }
            carryBuildError = existing.lastBuildError
            carryPartialContent = existing.partialContent
            carryPartialReasoning = existing.partialReasoning
            onStep(context.getString(if (BuildConfig.LLM_COACH_ENABLED) R.string.step_resume else R.string.step_resume_local))
            emit(ThinkKind.STAGE, context.getString(R.string.stage_resume))
            if (carryPartialContent.isNotBlank() || carryPartialReasoning.isNotBlank()) {
                emit(ThinkKind.STAGE, context.getString(R.string.stage_resume_drafts))
                if (carryPartialReasoning.isNotBlank()) {
                    emit(ThinkKind.REASONING, carryPartialReasoning)
                }
                if (carryPartialContent.isNotBlank()) {
                    emit(ThinkKind.CONTENT, carryPartialContent)
                }
            }
        } else {
            work = File(context.filesDir, "work/${UUID.randomUUID()}")
            work.mkdirs()
            Checkpoint.clear(context)

            emit(ThinkKind.STAGE, context.getString(R.string.stage_validate))
            onStep(context.getString(R.string.step_prepare))
            val prep = JSONObject(PythonBridge.prepare(pgnText, work.absolutePath))
            require(prep.getInt("verified_plies") in 1..600) { context.getString(R.string.pgn_limit) }
            val headers = prep.getJSONObject("headers")
            val opponent =
                if (userColor == "white") headers.optString("Black", "?") else headers.optString("White", "?")
            onStep(context.getString(R.string.step_prepare_done, prep.getInt("verified_plies"), opponent))

            emit(ThinkKind.STAGE, context.getString(R.string.stage_engine))
            onStep(context.getString(R.string.step_engine))
            val engineBinary = EnginePack.resolveBinary(context)
            val analysis = UciEngine(engineBinary) { runContext.ensureActive() }.use { engine ->
                val threads = maxOf(1, minOf(4, Runtime.getRuntime().availableProcessors() / 2))
                engine.configure(threads, 128)
                onStep(context.getString(R.string.step_screen, engine.engineName))
                val positions = JSONObject(File(work, "positions.json").readText())
                AnalysisRunner.analyze(engine, positions, userColor, Prefs.screenMs, Prefs.refineMs, onProgress)
            }
            File(work, "analysis.json").writeText(analysis.toString(2))
            Checkpoint.save(
                context,
                Checkpoint(fp, work.absolutePath, Checkpoint.STAGE_ANALYZED),
            )
        }

        val archiveDate = LocalDate.now().toString()
        val timezone = TimeZone.getDefault().id
        val prompt = JSONObject(
            PythonBridge.buildCoachPrompt(
                File(work, "positions.json").absolutePath,
                File(work, "analysis.json").absolutePath,
                userColor,
                archiveDate,
                timezone,
                language,
            )
        )
        val system = prompt.getString("system")
        val baseUser = prompt.getString("user")
        val (coachUrl, coachKey) = if (BuildConfig.LLM_COACH_ENABLED && !Prefs.forceFallbackCoach) {
            CoachEndpoint.resolve(context)
        } else {
            "" to ""
        }
        val coach = if (coachKey.isNotBlank()) {
            LlmCoach(coachUrl, coachKey, Prefs.model, Prefs.deepThink)
        } else {
            null
        }

        suspend fun finishWithReviewJson(reviewJson: String, modeLabel: String): Result {
            val reviewObj = JSONObject(reviewJson)
                .put("language", language)
                .put("user_color", userColor)
                .put("archive_date", archiveDate)
                .put("timezone", timezone)
                .put("coaching_mode", modeLabel)
            if (modeLabel == "llm") {
                // Explicit AI-generated label for store / content-compliance disclosure.
                val stamp = when (language) {
                    "zh" -> "【人工智能生成】本页讲解由你配置的云端模型生成，可能不准确；着法经本地引擎与规则校验。"
                    "ja" -> "【AI生成】この解説は設定したクラウドモデルが生成したもので、誤りがあり得ます。手順は端末側で検証しています。"
                    else -> "[AI-generated] Coaching text came from your configured cloud model and may be inaccurate; moves were checked on-device."
                }
                val prior = reviewObj.optString("provenance", "").trim()
                val alreadyLabeled = prior.contains("人工智能生成") ||
                    prior.contains("AI-generated") ||
                    prior.contains("AI生成")
                if (!alreadyLabeled) {
                    reviewObj.put("provenance", if (prior.isEmpty()) stamp else "$stamp $prior")
                }
            }
            File(work, "review.json").writeText(reviewObj.toString())
            runContext.ensureActive()
            // A failed render/archive must never poison the next repair attempt.
            val staging = File(work, "site-staging-${UUID.randomUUID()}")
            staging.mkdirs()
            emit(ThinkKind.STAGE, context.getString(R.string.stage_build))
            onStep(context.getString(R.string.step_build) + " · " + modeLabel)
            PythonBridge.buildReview(
                File(work, "normalized.pgn").absolutePath,
                File(work, "review.json").absolutePath,
                staging.absolutePath,
                File(templateDir, "review-template.html").absolutePath,
                File(work, "analysis.json").absolutePath,
            )
            onStep(context.getString(R.string.step_archive))
            runContext.ensureActive()
            return withContext(NonCancellable) {
            val reviewsDir = File(context.filesDir, "chess-reviews")
            val html = archive(staging, reviewsDir)
            val pgn = File(html.parentFile, html.nameWithoutExtension + ".pgn")
            // Receipt precedes index generation. A resumed task repairs the index from these
            // saved files instead of requesting the model again or creating another archive.
            writeAtomic(File(work, "published.json"), JSONObject().put("html", html.name)
                .put("engineOnly", modeLabel == "fallback").toString())
            try {
                PythonBridge.buildLibrary(
                    reviewsDir.absolutePath,
                    File(templateDir, "library-template.html").absolutePath,
                    language,
                )
            } catch (e: Exception) {
                // These two files were created by this attempt. Keep the previous
                // atomic library index intact and let a retry start cleanly.
                html.delete()
                pgn.delete()
                AtomicFile(File(work, "published.json")).delete()
                throw e
            }
            // Secondary history/transcript writes must not turn a saved review
            // into another paid model request or a duplicate archive entry.
            runCatching {
                ProgressStore.recordFromFiles(context, File(work, "analysis.json"), html, userColor, pgnText)
                File(work, "ai-process.txt").writeText(transcript.toString(), Charsets.UTF_8)
                File(work, "ai-process.txt").copyTo(
                    File(reviewsDir, html.nameWithoutExtension + ".ai.txt"), overwrite = true,
                )
            }.onFailure { Log.w("ChessReview", "Review saved; supplementary history could not be written", it) }
            // Keep this task's receipt until a different task replaces the checkpoint.
            onStep(context.getString(R.string.step_done))
            Result(html, pgn, modeLabel == "fallback")
            }
        }

        suspend fun runFallback(reason: String): Result {
            emit(ThinkKind.STAGE, "Offline / engine coach")
            onStep(context.getString(R.string.step_fallback, reason))
            val reviewJson = PythonBridge.buildFallbackReview(
                File(work, "positions.json").absolutePath,
                File(work, "analysis.json").absolutePath,
                userColor,
                archiveDate,
                timezone,
                language,
                File(work, "review.json").absolutePath,
            )
            return finishWithReviewJson(reviewJson, "fallback")
        }

        if (Prefs.forceFallbackCoach || coach == null) {
            return@withContext runFallback(
                if (Prefs.forceFallbackCoach) "forced" else "no-key",
            )
        }

        if (!Prefs.deepThink) {
            emit(ThinkKind.STAGE, context.getString(R.string.stage_no_deep_think))
        }

        // A fully received response is durable before rendering begins. Interrupted rendering
        // retries locally; partial streaming drafts never count as a completed response.
        val cachedResponse = File(work, "coach-response.json")
        if (cachedResponse.isFile && carryBuildError.isBlank()) {
            try { return@withContext finishWithReviewJson(cachedResponse.readText(), "llm") }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (!repairable(e)) throw e
                carryBuildError = e.message.orEmpty()
            }
        }

        var lastError: Exception? = null
        val buildErrors = mutableListOf<String>().apply {
            if (carryBuildError.isNotBlank()) add(carryBuildError)
        }
        var shownChars = 0
        var partialReasoning = StringBuilder()
        var partialContent = StringBuilder()
        var lastCheckpointFlush = 0L

        fun flushCheckpoint(stage: String, buildError: String = "") {
            Checkpoint.save(
                context,
                Checkpoint(
                    fingerprint = fp,
                    workDir = work.absolutePath,
                    stage = stage,
                    lastBuildError = buildError,
                    partialReasoning = partialReasoning.toString(),
                    partialContent = partialContent.toString(),
                ),
            )
        }

        fun appendResumeHints(user: String): String {
            // Prompt-side text; kept in Chinese since models handle mixed-language evidence fine.
            var u = user
            if (carryBuildError.isNotBlank()) {
                u += "\n\n上一次输出未能通过规则校验，错误是：\n$carryBuildError\n请修正问题后重新输出完整的 JSON 对象。"
            }
            if (carryPartialContent.isNotBlank() || carryPartialReasoning.isNotBlank()) {
                u += "\n\n上次请求中断前的草稿如下，请在此基础上输出完整合法的 JSON 对象（不要只输出片段）："
                if (carryPartialReasoning.isNotBlank()) {
                    u += "\n\n【思考摘要】\n" + carryPartialReasoning.takeLast(6000)
                }
                if (carryPartialContent.isNotBlank()) {
                    u += "\n\n【撰写草稿】\n" + carryPartialContent.takeLast(12000)
                }
            }
            return u
        }

        try {
            for (attempt in 1..3) {
                partialReasoning = StringBuilder()
                partialContent = StringBuilder()
                lastCheckpointFlush = 0L

                val user = if (attempt == 1) {
                    appendResumeHints(baseUser)
                } else {
                    baseUser + "\n\n此前输出的校验错误如下，请一次修复全部问题：\n" + buildErrors.distinct().joinToString("\n") +
                        "\n请修正问题后重新输出完整的 JSON 对象。"
                }
                emit(
                    ThinkKind.STAGE,
                    if (attempt == 1) context.getString(R.string.stage_llm)
                    else context.getString(R.string.stage_llm_fix, attempt),
                )
                onStep(
                    if (attempt == 1) context.getString(R.string.step_llm)
                    else context.getString(R.string.step_llm_fix)
                )
                flushCheckpoint(
                    Checkpoint.STAGE_COACHING,
                    if (attempt == 1) carryBuildError else lastError?.message.orEmpty(),
                )

                val reviewJson = try {
                    coach!!.complete(
                        system,
                        user,
                        onDelta = { reasoningDelta, contentDelta, reasoningChars, contentChars ->
                            if (reasoningDelta.isNotEmpty()) {
                                partialReasoning.append(reasoningDelta)
                                emit(ThinkKind.REASONING, reasoningDelta)
                            }
                            if (contentDelta.isNotEmpty()) {
                                partialContent.append(contentDelta)
                                emit(ThinkKind.CONTENT, contentDelta)
                            }
                            shownChars = maxOf(shownChars, reasoningChars + contentChars)
                            if (reasoningChars > 0 || contentChars > 0) {
                                onStep(
                                    when {
                                        contentChars > 0 -> context.getString(R.string.step_llm_write, shownChars)
                                        reasoningChars > 0 -> context.getString(R.string.step_llm_think, shownChars)
                                        else -> context.getString(R.string.step_llm_wait)
                                    },
                                )
                            }
                            val now = System.currentTimeMillis()
                            if (now - lastCheckpointFlush >= 2000) {
                                lastCheckpointFlush = now
                                flushCheckpoint(
                                    Checkpoint.STAGE_COACHING,
                                    if (attempt == 1) carryBuildError else lastError?.message.orEmpty(),
                                )
                            }
                        },
                        onRetry = { n ->
                            emit(ThinkKind.STAGE, context.getString(R.string.stage_retry, n))
                            onStep(context.getString(R.string.step_retry))
                        },
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    flushCheckpoint(
                        Checkpoint.STAGE_COACHING,
                        if (attempt == 1) carryBuildError else lastError?.message.orEmpty(),
                    )
                    // Network / quota failures → deterministic engine review instead of hard fail.
                    return@withContext runFallback(e.message ?: "llm-error")
                }

                carryPartialContent = ""
                carryPartialReasoning = ""
                carryBuildError = ""
                writeAtomic(cachedResponse, reviewJson)

                try {
                    return@withContext finishWithReviewJson(reviewJson, "llm")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!repairable(e)) throw e
                    lastError = e
                    buildErrors.add(e.message.orEmpty())
                    flushCheckpoint(Checkpoint.STAGE_BUILD_FAILED, e.message.orEmpty())
                    if (attempt == 3) {
                        return@withContext runFallback(e.message ?: "build-error")
                    }
                    continue
                }
            }
            return@withContext runFallback(lastError?.message ?: "exhausted")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            runCatching {
                File(work, "ai-process.txt").writeText(transcript.toString(), Charsets.UTF_8)
            }
            if (File(work, "analysis.json").isFile) {
                return@withContext runFallback(e.message ?: "error")
            }
            throw e
        }
        } finally {
            runMutex.unlock()
        }
    }

    private fun writeAtomic(file: File, text: String) {
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try { output.write(text.toByteArray(Charsets.UTF_8)); atomic.finishWrite(output) }
        catch (e: Exception) { atomic.failWrite(output); throw e }
    }

    private fun repairable(error: Exception): Boolean = error is org.json.JSONException ||
        (error is com.chaquo.python.PyException && listOf("ValueError", "TypeError", "KeyError").any { error.message?.contains(it) == true })

    /** Copy staging HTML+PGN into chess-reviews/, suffixing _02/_03/… on name conflicts. */
    private fun archive(staging: File, reviewsDir: File): File {
        reviewsDir.mkdirs()
        val stagedHtml = staging.listFiles { f -> f.extension == "html" }!!
            .singleOrNull() ?: error(context.getString(R.string.err_no_html))
        var target = File(reviewsDir, stagedHtml.name)
        var n = 2
        while (target.exists() || File(reviewsDir, target.nameWithoutExtension + ".pgn").exists()) {
            target = File(reviewsDir, stagedHtml.nameWithoutExtension + "_%02d".format(n) + ".html")
            n++
        }
        val stagedPgn = File(staging, stagedHtml.nameWithoutExtension + ".pgn")
        val targetPgn = File(reviewsDir, target.nameWithoutExtension + ".pgn")
        try {
            stagedPgn.copyTo(targetPgn, overwrite = false)
            stagedHtml.copyTo(target, overwrite = false)
        } catch (e: Exception) {
            target.delete()
            targetPgn.delete()
            throw e
        }
        return target
    }

    /** Templates ship as assets; refresh on every run so app updates replace stale copies. */
    private fun ensureTemplates(): File {
        val dir = File(context.filesDir, "templates")
        dir.mkdirs()
        for (name in listOf("review-template.html", "library-template.html")) {
            val out = File(dir, name)
            context.assets.open(name).use { input ->
                out.outputStream().use { output -> input.copyTo(output) }
            }
        }
        return dir
    }
}
