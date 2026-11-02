package com.mission9lab.chessreview.py

import com.chaquo.python.Python

/**
 * Thin typed wrapper over android_bridge.py. Every bridge function returns a JSON string so the
 * Kotlin side only deals with org.json — no Chaquopy type mapping at call sites.
 */
object PythonBridge {
    private fun mod() = Python.getInstance().getModule("android_bridge")

    fun prepare(pgnText: String, outDir: String): String =
        mod().callAttr("prepare", pgnText, outDir).toString()

    fun buildReview(
        pgnPath: String,
        reviewJsonPath: String,
        outDir: String,
        templatePath: String,
        analysisPath: String? = null,
    ): String =
        mod().callAttr(
            "build_review_html",
            pgnPath,
            reviewJsonPath,
            outDir,
            templatePath,
            analysisPath,
        ).toString()

    fun buildLibrary(reviewsDir: String, templatePath: String, language: String): String =
        mod().callAttr("build_library_index", reviewsDir, templatePath, language).toString()

    fun buildCoachPrompt(
        positionsJsonPath: String,
        analysisJsonPath: String,
        userColor: String,
        archiveDate: String,
        timezone: String,
        language: String,
    ): String = mod().callAttr(
        "build_coach_prompt", positionsJsonPath, analysisJsonPath, userColor, archiveDate, timezone, language
    ).toString()

    fun buildFallbackReview(
        positionsJsonPath: String,
        analysisJsonPath: String,
        userColor: String,
        archiveDate: String,
        timezone: String,
        language: String,
        outPath: String,
    ): String = mod().callAttr(
        "build_fallback_review_json",
        positionsJsonPath,
        analysisJsonPath,
        userColor,
        archiveDate,
        timezone,
        language,
        outPath,
    ).toString()
}
