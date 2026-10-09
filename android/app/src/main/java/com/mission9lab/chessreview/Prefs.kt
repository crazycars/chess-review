package com.mission9lab.chessreview

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

object Prefs {
    private const val FILE = "chess_review_prefs"
    const val DEFAULT_BASE_URL = "https://open.bigmodel.cn/api/paas/v4/"
    const val DEFAULT_MODEL = "glm-4.6"
    const val DEFAULT_SCREEN_MS = 300L
    const val DEFAULT_REFINE_MS = 1500L

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    }

    var baseUrl: String
        get() = prefs.getString("base_url", DEFAULT_BASE_URL) ?: DEFAULT_BASE_URL
        set(value) = prefs.edit().putString("base_url", value).apply()

    var apiKey: String
        get() = prefs.getString("api_key", "") ?: ""
        set(value) = prefs.edit().putString("api_key", value).apply()

    var model: String
        get() = prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL
        set(value) = prefs.edit().putString("model", value).apply()

    var screenMs: Long
        get() = prefs.getString("screen_ms", null)?.toLongOrNull() ?: DEFAULT_SCREEN_MS
        set(value) = prefs.edit().putString("screen_ms", value.toString()).apply()

    var refineMs: Long
        get() = prefs.getString("refine_ms", null)?.toLongOrNull() ?: DEFAULT_REFINE_MS
        set(value) = prefs.edit().putString("refine_ms", value.toString()).apply()

    var deepThink: Boolean
        get() = prefs.getBoolean("deep_think", false)
        set(value) = prefs.edit().putBoolean("deep_think", value).apply()

    /** Coaching/page language: "system" | "zh" | "en" | "ja". */
    var language: String
        get() = prefs.getString("language", "system") ?: "system"
        set(value) = prefs.edit().putString("language", value).apply()

    /** Resolve "system" against the device locale; unsupported locales fall back to English. */
    fun resolveLanguage(context: Context): String {
        val saved = language
        if (saved != "system") return saved
        val tag = context.resources.configuration.locales[0].language
        return when {
            tag.startsWith("zh") -> "zh"
            tag == "ja" -> "ja"
            else -> "en"
        }
    }

    /** Apply the app-UI locale override (AppCompat per-app locales). */
    fun applyAppLocale() {
        val target = if (language == "system") "" else language
        val locales = if (target.isEmpty()) LocaleListCompat.getEmptyLocaleList()
        else LocaleListCompat.forLanguageTags(target)
        if (AppCompatDelegate.getApplicationLocales() != locales) {
            AppCompatDelegate.setApplicationLocales(locales)
        }
    }
}
