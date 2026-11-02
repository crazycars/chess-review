package com.mission9lab.chessreview.pipeline

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Single active resume point under filesDir/work/checkpoint.json.
 * Same PGN + color can skip Stockfish and continue coaching with prior drafts.
 */
internal data class Checkpoint(
    val fingerprint: String,
    val workDir: String,
    val stage: String,
    val lastBuildError: String = "",
    val partialReasoning: String = "",
    val partialContent: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("fingerprint", fingerprint)
        .put("workDir", workDir)
        .put("stage", stage)
        .put("lastBuildError", lastBuildError)
        .put("partialReasoning", partialReasoning)
        .put("partialContent", partialContent)

    companion object {
        const val STAGE_ANALYZED = "analyzed"
        const val STAGE_COACHING = "coaching"
        const val STAGE_BUILD_FAILED = "build_failed"

        private const val FILE_NAME = "checkpoint.json"

        fun fingerprint(pgnText: String, userColor: String): String {
            val raw = pgnText.trim() + "\u0000" + userColor
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun file(context: Context): File = File(context.filesDir, "work/$FILE_NAME")

        fun load(context: Context): Checkpoint? {
            val f = file(context)
            if (!f.isFile) return null
            return runCatching {
                val o = JSONObject(AtomicFile(f).openRead().bufferedReader().use { it.readText() })
                Checkpoint(
                    fingerprint = o.getString("fingerprint"),
                    workDir = o.getString("workDir"),
                    stage = o.getString("stage"),
                    lastBuildError = o.optString("lastBuildError", ""),
                    partialReasoning = o.optString("partialReasoning", ""),
                    partialContent = o.optString("partialContent", ""),
                )
            }.getOrNull()
        }

        fun save(context: Context, checkpoint: Checkpoint) {
            val f = file(context)
            f.parentFile?.mkdirs()
            val atomic = AtomicFile(f)
            val output = atomic.startWrite()
            try {
                output.write(checkpoint.toJson().toString(2).toByteArray(Charsets.UTF_8))
                atomic.finishWrite(output)
            } catch (e: Exception) { atomic.failWrite(output); throw e }
        }

        fun clear(context: Context) {
            AtomicFile(file(context)).delete()
        }

        fun canResumeEngine(cp: Checkpoint?): Boolean {
            if (cp == null) return false
            val work = File(cp.workDir)
            return File(work, "positions.json").isFile &&
                File(work, "analysis.json").isFile &&
                File(work, "normalized.pgn").isFile
        }
    }
}
