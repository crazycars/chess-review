package com.mission9lab.chessreview.engine

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round

/**
 * Kotlin mirror of skills/.../scripts/classify.py — keep thresholds in sync.
 */
object Classify {
    private const val BEST = 10
    private const val EXCELLENT = 25
    private const val GOOD = 50
    private const val INACCURACY = 100
    private const val MISTAKE = 200

    fun classifyCpl(cpl: Int, isBook: Boolean = false): String {
        if (isBook) return "book"
        val loss = max(0, cpl)
        return when {
            loss <= BEST -> "best"
            loss <= EXCELLENT -> "excellent"
            loss <= GOOD -> "good"
            loss <= INACCURACY -> "inaccuracy"
            loss <= MISTAKE -> "mistake"
            else -> "blunder"
        }
    }

    fun annotate(analysis: JSONObject, bookPlies: Set<Int> = emptySet()): Double? {
        val rows = analysis.optJSONArray("rows") ?: JSONArray()
        val counts = JSONObject()
        for (k in listOf("best", "excellent", "good", "book", "inaccuracy", "mistake", "blunder", "miss")) {
            counts.put(k, 0)
        }
        val userCpls = ArrayList<Int>()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            if (!row.optBoolean("is_user")) {
                row.put("cpl", JSONObject.NULL)
                row.put("classification", JSONObject.NULL)
                continue
            }
            val raw = when {
                row.has("loss_rank_refined") && !row.isNull("loss_rank_refined") ->
                    row.getLong("loss_rank_refined")
                else -> row.optLong("loss_rank", 0)
            }
            val displayCpl = min(max(0, raw.toInt()), 1000)
            var cls = classifyCpl(displayCpl, row.optInt("ply", -1) in bookPlies)
            val before = row.optJSONObject("before_refined") ?: row.optJSONObject("before")
            val after = row.optJSONObject("after_refined") ?: row.optJSONObject("after")
            val beforeMate = before?.opt("mate")
            val afterMate = after?.opt("mate")
            val hadMate = beforeMate != null && beforeMate != JSONObject.NULL && before.optInt("mate") > 0
            // After our move, engine scores are from the opponent's perspective.
            val keptMate = afterMate != null && afterMate != JSONObject.NULL && after.optInt("mate") <= 0
            if (hadMate && !keptMate && displayCpl >= MISTAKE) cls = "miss"
            row.put("cpl", displayCpl)
            row.put("classification", cls)
            counts.put(cls, counts.optInt(cls) + 1)
            userCpls.add(displayCpl)
        }
        val accuracy = if (userCpls.isEmpty()) null else accuracyFromCpls(userCpls)
        analysis.put("classification_counts", counts)
        if (accuracy != null) analysis.put("accuracy", accuracy)
        else analysis.put("accuracy", JSONObject.NULL)
        return accuracy
    }

    fun accuracyFromCpls(cpls: List<Int>): Double {
        val scores = cpls.map { cpl ->
            val x = max(0, min(1000, cpl)).toDouble()
            1.0 / (1.0 + (x / 90.0).pow(1.35))
        }
        return round(1000.0 * scores.sum() / scores.size) / 10.0
    }
}
