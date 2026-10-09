package com.mission9lab.chessreview.pipeline

import android.content.Context
import com.mission9lab.chessreview.Prefs
import com.mission9lab.chessreview.R
import com.mission9lab.chessreview.engine.AnalysisRunner
import com.mission9lab.chessreview.engine.UciEngine
import com.mission9lab.chessreview.llm.LlmCoach
import com.mission9lab.chessreview.py.PythonBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.util.TimeZone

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

    data class Result(val html: File, val pgn: File)

    enum class ThinkKind { STAGE, REASONING, CONTENT }

    suspend fun run(
        pgnText: String,
        userColor: String,
        onStep: (String) -> Unit,
        onProgress: (done: Int, total: Int) -> Unit,
        onThinkDelta: (kind: ThinkKind, text: String) -> Unit = { _, _ -> },
    ): Result = withContext(Dispatchers.Default) {
        val templateDir = ensureTemplates()
        val language = Prefs.resolveLanguage(context)

        val fp = Checkpoint.fingerprint(pgnText, userColor)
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
            carryBuildError = existing.lastBuildError
            carryPartialContent = existing.partialContent
            carryPartialReasoning = existing.partialReasoning
            onStep(context.getString(R.string.step_resume))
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
            work = File(context.filesDir, "work/${System.currentTimeMillis()}")
            work.mkdirs()
            Checkpoint.clear(context)

            emit(ThinkKind.STAGE, context.getString(R.string.stage_validate))
            onStep(context.getString(R.string.step_prepare))
            val prep = JSONObject(PythonBridge.prepare(pgnText, work.absolutePath))
            val headers = prep.getJSONObject("headers")
            val opponent =
                if (userColor == "white") headers.optString("Black", "?") else headers.optString("White", "?")
            onStep(context.getString(R.string.step_prepare_done, prep.getInt("verified_plies"), opponent))

            emit(ThinkKind.STAGE, context.getString(R.string.stage_engine))
            onStep(context.getString(R.string.step_engine))
            val engineBinary = File(context.applicationInfo.nativeLibraryDir, "libstockfish.so")
            val analysis = UciEngine(engineBinary).use { engine ->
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

        val prompt = JSONObject(
            PythonBridge.buildCoachPrompt(
                File(work, "positions.json").absolutePath,
                File(work, "analysis.json").absolutePath,
                userColor,
                LocalDate.now().toString(),
                TimeZone.getDefault().id,
                language,
            )
        )
        val system = prompt.getString("system")
        val baseUser = prompt.getString("user")
        val coach = LlmCoach(Prefs.baseUrl, Prefs.apiKey, Prefs.model, Prefs.deepThink)

        if (!Prefs.deepThink) {
            emit(ThinkKind.STAGE, context.getString(R.string.stage_no_deep_think))
        }

        var lastError: Exception? = null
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
                    baseUser + "\n\n上一次输出未能通过规则校验，错误是：\n" + lastError?.message +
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
                    coach.complete(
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
                } catch (e: Exception) {
                    // Keep prior validation error if any; do not treat network failures as build errors.
                    flushCheckpoint(
                        Checkpoint.STAGE_COACHING,
                        if (attempt == 1) carryBuildError else lastError?.message.orEmpty(),
                    )
                    throw e
                }

                // Full JSON received — do not re-inject the interrupted draft on later attempts.
                carryPartialContent = ""
                carryPartialReasoning = ""
                carryBuildError = ""

                // The language field selects the page chrome; force it from the app setting
                // rather than trusting the model to echo it back.
                File(work, "review.json").writeText(
                    JSONObject(reviewJson).put("language", language).toString()
                )

                val staging = File(work, "site-staging-$attempt")
                staging.mkdirs()
                emit(ThinkKind.STAGE, context.getString(R.string.stage_build))
                onStep(context.getString(R.string.step_build))
                try {
                    PythonBridge.buildReview(
                        File(work, "normalized.pgn").absolutePath,
                        File(work, "review.json").absolutePath,
                        staging.absolutePath,
                        File(templateDir, "review-template.html").absolutePath,
                        File(work, "analysis.json").absolutePath,
                    )
                } catch (e: Exception) {
                    lastError = e
                    flushCheckpoint(Checkpoint.STAGE_BUILD_FAILED, e.message.orEmpty())
                    if (attempt == 3) throw e
                    continue
                }

                onStep(context.getString(R.string.step_archive))
                val reviewsDir = File(context.filesDir, "chess-reviews")
                val html = archive(staging, reviewsDir)
                val pgn = File(html.parentFile, html.nameWithoutExtension + ".pgn")
                PythonBridge.buildLibrary(
                    reviewsDir.absolutePath,
                    File(templateDir, "library-template.html").absolutePath,
                    language,
                )
                Checkpoint.clear(context)
                emit(ThinkKind.STAGE, context.getString(R.string.stage_done))
                onStep(context.getString(R.string.step_done))
                File(work, "ai-process.txt").writeText(transcript.toString(), Charsets.UTF_8)
                File(work, "ai-process.txt").copyTo(
                    File(reviewsDir, html.nameWithoutExtension + ".ai.txt"),
                    overwrite = true,
                )
                return@withContext Result(html, pgn)
            }
            throw lastError ?: IllegalStateException("unreachable")
        } catch (e: Exception) {
            runCatching {
                File(work, "ai-process.txt").writeText(transcript.toString(), Charsets.UTF_8)
            }
            if (File(work, "analysis.json").isFile) {
                val buildErr = lastError?.message ?: carryBuildError
                flushCheckpoint(
                    if (lastError != null) Checkpoint.STAGE_BUILD_FAILED else Checkpoint.STAGE_COACHING,
                    buildErr,
                )
            }
            throw e
        }
    }

    /** Copy staging HTML+PGN into chess-reviews/, suffixing _02/_03/… on name conflicts. */
    private fun archive(staging: File, reviewsDir: File): File {
        reviewsDir.mkdirs()
        val stagedHtml = staging.listFiles { f -> f.extension == "html" }!!
            .singleOrNull() ?: error(context.getString(R.string.err_no_html))
        var target = File(reviewsDir, stagedHtml.name)
        var n = 2
        while (target.exists()) {
            target = File(reviewsDir, stagedHtml.nameWithoutExtension + "_%02d".format(n) + ".html")
            n++
        }
        stagedHtml.copyTo(target, overwrite = false)
        staging.listFiles { f -> f.extension == "pgn" }?.forEach {
            it.copyTo(File(target.parentFile, target.nameWithoutExtension + ".pgn"), overwrite = false)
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
