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

    @Synchronized fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        SecureStore.init(context)
    }

    var baseUrl: String
        get() = prefs.getString("base_url", DEFAULT_BASE_URL) ?: DEFAULT_BASE_URL
        set(value) = prefs.edit().putString("base_url", value).apply()

    /** Stored in Android Keystore-backed EncryptedSharedPreferences (not plaintext prefs). */
    var apiKey: String
        get() = SecureStore.apiKey
        set(value) {
            SecureStore.apiKey = value
        }

    var model: String
        get() = prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL
        set(value) = prefs.edit().putString("model", value).apply()

    var screenMs: Long
        get() = (prefs.getString("screen_ms", null)?.toLongOrNull() ?: DEFAULT_SCREEN_MS).coerceIn(50, 2000)
        set(value) = prefs.edit().putString("screen_ms", value.toString()).apply()

    var refineMs: Long
        get() = (prefs.getString("refine_ms", null)?.toLongOrNull() ?: DEFAULT_REFINE_MS).coerceIn(100, 10000)
        set(value) = prefs.edit().putString("refine_ms", value.toString()).apply()

    var deepThink: Boolean
        get() = prefs.getBoolean("deep_think", false)
        set(value) = prefs.edit().putBoolean("deep_think", value).apply()

    /** Coaching/page language: "system" | "zh" | "en" | "ja". */
    var language: String
        get() = prefs.getString("language", "system") ?: "system"
        set(value) = prefs.edit().putString("language", value).apply()

    /** First-run onboarding completed (or skipped). */
    var onboardingDone: Boolean
        get() = prefs.getBoolean("onboarding_done", false)
        set(value) = prefs.edit().putBoolean("onboarding_done", value).apply()

    /** User acknowledged that PGN/prompts leave the device to their chosen LLM host. */
    var privacyAck: Boolean
        get() = prefs.getBoolean("privacy_ack", false)
        set(value) = prefs.edit().putBoolean("privacy_ack", value).apply()

    /**
     * When true, coaching uses BuildConfig.HOSTED_COACH_URL with the device install id
     * as bearer (quota enforced server-side). When false, uses baseUrl + user API key (BYO).
     */
    var useHostedCoach: Boolean
        get() = prefs.getBoolean("use_hosted_coach", false)
        set(value) = prefs.edit().putBoolean("use_hosted_coach", value).apply()

    /**
     * Prefer deterministic engine-only review (skip LLM even if configured).
     * Default true for store strategy A: local engine primary, cloud AI optional BYOK.
     */
    var forceFallbackCoach: Boolean
        get() = prefs.getBoolean("force_fallback_coach", true)
        set(value) = prefs.edit().putBoolean("force_fallback_coach", value).apply()

    var lichessUsername: String
        get() = prefs.getString("lichess_username", "") ?: ""
        set(value) = prefs.edit().putString("lichess_username", value).apply()

    var chessComUsername: String
        get() = prefs.getString("chesscom_username", "") ?: ""
        set(value) = prefs.edit().putString("chesscom_username", value).apply()

    fun hasApiKey(): Boolean = apiKey.isNotBlank()

    /** Coaching is available via hosted proxy, BYO key, or offline fallback. */
    fun canStartReview(): Boolean = privacyAck || forceFallbackCoach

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
