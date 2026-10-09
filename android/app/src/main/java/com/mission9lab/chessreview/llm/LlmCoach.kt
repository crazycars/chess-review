package com.mission9lab.chessreview.llm

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Minimal OpenAI-compatible chat-completions client (works with GLM / OpenAI style endpoints).
 *
 * Uses SSE streaming: a non-streaming completion can sit idle for over a minute while the model
 * generates, and mobile gateways reset such quiet HTTP/2 streams ("stream was reset: CANCEL").
 * Streaming keeps bytes flowing and lets us use a generous between-chunks read timeout instead.
 * One automatic retry covers transient connection resets.
 */
class LlmCoach(
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val deepThink: Boolean = false,
) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS) // max pause between SSE chunks (thinking pauses)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /**
     * @param onDelta called for each SSE chunk with raw reasoning/content fragments and running totals
     * @param onRetry called before an IO retry (attempt is 1-based for the upcoming try)
     */
    suspend fun complete(
        system: String,
        user: String,
        onDelta: (reasoningDelta: String, contentDelta: String, reasoningChars: Int, contentChars: Int) -> Unit =
            { _, _, _, _ -> },
        onRetry: (attempt: Int) -> Unit = {},
    ): String = withContext(Dispatchers.IO) {
        var last: IOException? = null
        repeat(2) { attempt ->
            if (attempt > 0) onRetry(attempt + 1)
            try {
                return@withContext completeOnce(system, user, onDelta)
            } catch (e: IOException) {
                Log.w(TAG, "LLM call attempt ${attempt + 1} failed", e)
                last = e
            }
        }
        throw last ?: IOException("LLM request failed")
    }

    private fun completeOnce(
        system: String,
        user: String,
        onDelta: (reasoningDelta: String, contentDelta: String, reasoningChars: Int, contentChars: Int) -> Unit,
    ): String {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", system))
            .put(JSONObject().put("role", "user").put("content", user))
        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("temperature", 0.3)
            .put("stream", true)
        // GLM thinking toggle; only endpoints known to accept it, so strict OpenAI servers don't 400.
        val host = baseUrl.lowercase()
        if (!deepThink && (host.contains("z.ai") || host.contains("bigmodel"))) {
            body.put("thinking", JSONObject().put("type", "disabled"))
        }
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + "/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "text/event-stream")
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                val text = resp.body?.string() ?: ""
                throw IOException("API 错误 ${resp.code}：${text.take(600)}")
            }
            val source = resp.body?.source() ?: throw IOException("空响应体")
            val content = StringBuilder()
            val reasoning = StringBuilder()
            var lastStatusReport = -1
            while (true) {
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val payload = line.removePrefix("data:").trim()
                if (payload.isEmpty()) continue
                if (payload == "[DONE]") break
                val delta = runCatching { JSONObject(payload) }.getOrNull()
                    ?.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("delta") ?: continue
                val think = delta.optString("reasoning_content", "")
                val piece = delta.optString("content", "")
                if (think.isNotEmpty()) reasoning.append(think)
                if (piece.isNotEmpty()) content.append(piece)
                if (think.isNotEmpty() || piece.isNotEmpty()) {
                    onDelta(think, piece, reasoning.length, content.length)
                }
                // Status-line throttle is left to the caller; still fire a zero-delta nudge every ~200 chars
                // so progress labels stay responsive even when the UI batches transcript updates.
                val total = reasoning.length + content.length
                if (total - lastStatusReport >= 200) {
                    lastStatusReport = total
                    onDelta("", "", reasoning.length, content.length)
                }
            }
            if (content.isBlank()) throw IOException("AI 返回了空内容")
            return extractJson(content.toString())
        }
    }

    companion object {
        private const val TAG = "ChessReview"

        /** LLMs like code fences; return the outermost {...} object only. */
        fun extractJson(content: String): String {
            val cleaned = content.replace("```json", "").replace("```", "")
            val start = cleaned.indexOf('{')
            val end = cleaned.lastIndexOf('}')
            if (start < 0 || end <= start) {
                throw IOException("AI 回复中没有找到 JSON 对象")
            }
            return cleaned.substring(start, end + 1)
        }
    }
}
