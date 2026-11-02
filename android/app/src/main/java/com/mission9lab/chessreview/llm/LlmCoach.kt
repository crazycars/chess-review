package com.mission9lab.chessreview.llm

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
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
        .callTimeout(10, TimeUnit.MINUTES)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    /**
     * Lightweight connectivity check: non-streaming completion with max_tokens=1.
     * Returns a short success message or throws [IOException] with a readable reason.
     */
    suspend fun testConnection(): String = withContext(Dispatchers.IO) {
        val messages = JSONArray()
            .put(JSONObject().put("role", "user").put("content", "ping"))
        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("max_tokens", 1)
            .put("temperature", 0)
            .put("stream", false)
        val host = baseUrl.lowercase()
        if (host.contains("z.ai") || host.contains("bigmodel")) {
            body.put("thinking", JSONObject().put("type", "disabled"))
        }
        val probeClient = client.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + "/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        execute(probeClient, request) { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}")
            }
            val usedModel = runCatching { JSONObject(text).optString("model", model) }.getOrDefault(model)
            "连接成功 · 模型 $usedModel"
        }
    }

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
        currentCoroutineContext().ensureActive()
        // A provider may have billed a request even if its response was lost. No silent retry.
        completeOnce(system, user, onDelta)
    }

    private suspend fun completeOnce(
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

        return execute(client, request) { resp ->
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}")
            }
            val source = resp.body?.source() ?: throw IOException("空响应体")
            val content = StringBuilder()
            val reasoning = StringBuilder()
            var lastStatusReport = -1
            while (true) {
                if (source.exhausted()) break
                val line = source.readUtf8LineStrict(512 * 1024)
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
                if (content.length + reasoning.length > 2 * 1024 * 1024) throw IOException("response_too_large")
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
            extractJson(content.toString())
        }
    }

    /** Cancel the socket as well as the coroutine, including while reading SSE. */
    private suspend fun <T> execute(
        http: OkHttpClient, request: Request, read: (Response) -> T,
    ): T = coroutineScope {
        val call = http.newCall(request)
        val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            currentCoroutineContext().ensureActive()
            call.execute().use(read)
        } finally {
            cancellation.cancel()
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
