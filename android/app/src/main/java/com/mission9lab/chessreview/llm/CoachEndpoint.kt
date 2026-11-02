package com.mission9lab.chessreview.llm

import android.content.Context
import com.mission9lab.chessreview.BuildConfig
import com.mission9lab.chessreview.Prefs
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** This distribution only connects to a provider explicitly configured by its user. */
object CoachEndpoint {
    fun normalize(value: String): String {
        val url = value.trim().toHttpUrlOrNull() ?: error("invalid_endpoint")
        require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) { "invalid_endpoint" }
        require(url.isHttps || (BuildConfig.DEBUG && url.host in setOf("127.0.0.1", "localhost", "10.0.2.2"))) { "https_required" }
        return url.toString().trimEnd('/').removeSuffix("/chat/completions") + "/"
    }
    fun resolve(context: Context): Pair<String, String> {
        check(Prefs.privacyAck) { "consent_required" }
        return normalize(Prefs.baseUrl) to Prefs.apiKey
    }
}
