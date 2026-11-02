package com.mission9lab.chessreview.engine

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Optional cloud screening (M4): POST positions to the coach-proxy sibling endpoint.
 * Returns null when URL blank or request fails — caller keeps local AnalysisRunner.
 */
object CloudScreen {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    fun tryScreen(endpoint: String, bearer: String, positions: JSONObject): JSONObject? {
        if (endpoint.isBlank()) return null
        return try {
            val url = endpoint.trimEnd('/') + "/analyze"
            val body = positions.toString().toRequestBody("application/json".toMediaType())
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $bearer")
                .post(body)
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                JSONObject(resp.body?.string().orEmpty())
            }
        } catch (_: Exception) {
            null
        }
    }
}
