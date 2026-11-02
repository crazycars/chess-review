package com.mission9lab.chessreview.progress

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant

/**
 * Local progress archive: accuracy trends, classification counts, practice completion.
 * Stored as filesDir/progress/history.jsonl (one JSON object per line).
 */
object ProgressStore {
    private fun file(context: Context) = File(context.filesDir, "progress/history.jsonl")

    fun recordFromFiles(
        context: Context,
        analysisFile: File,
        htmlFile: File,
        userColor: String,
        pgnText: String,
    ) {
        val analysis = runCatching { JSONObject(analysisFile.readText()) }.getOrNull() ?: return
        val headers = analysis.optJSONObject("headers") ?: JSONObject()
        val entry = JSONObject()
            .put("ts", Instant.now().toString())
            .put("html", htmlFile.name)
            .put("user_color", userColor)
            .put("accuracy", analysis.opt("accuracy"))
            .put("classification_counts", analysis.optJSONObject("classification_counts"))
            .put("white", headers.optString("White"))
            .put("black", headers.optString("Black"))
            .put("opening", headers.optString("Opening"))
            .put("eco", headers.optString("ECO"))
            .put("result", headers.optString("Result"))
            .put("source", detectSource(pgnText))
            .put("practice_completed", 0)
            .put("practice_total", 0)
        append(context, entry)
        rewriteSummaryHtml(context)
    }

    fun markPractice(context: Context, htmlStem: String, completed: Int, total: Int) {
        // Append a practice update line; summary aggregates latest per html.
        append(
            context,
            JSONObject()
                .put("ts", Instant.now().toString())
                .put("html", if (htmlStem.endsWith(".html")) htmlStem else "$htmlStem.html")
                .put("practice_completed", completed)
                .put("practice_total", total)
                .put("type", "practice"),
        )
        rewriteSummaryHtml(context)
    }

    fun recent(context: Context, limit: Int = 50): List<JSONObject> {
        val f = file(context)
        if (!f.isFile) return emptyList()
        return f.readLines()
            .mapNotNull { line -> runCatching { JSONObject(line) }.getOrNull() }
            .takeLast(limit)
    }

    fun accuracyTrend(context: Context): List<Pair<String, Double>> {
        return recent(context, 100)
            .filter { it.optString("type") != "practice" && !it.isNull("accuracy") }
            .mapNotNull {
                val acc = it.optDouble("accuracy", Double.NaN)
                if (acc.isNaN()) null else it.optString("ts").take(10) to acc
            }
    }

    private fun append(context: Context, entry: JSONObject) {
        val f = file(context)
        f.parentFile?.mkdirs()
        f.appendText(entry.toString() + "\n")
    }

    private fun detectSource(pgn: String): String {
        val lower = pgn.lowercase()
        return when {
            "lichess.org" in lower -> "lichess"
            "chess.com" in lower -> "chesscom"
            else -> "paste"
        }
    }

    /** Tiny offline progress page linked from the library folder. */
    private fun rewriteSummaryHtml(context: Context) {
        val trend = accuracyTrend(context)
        val recent = recent(context, 30).filter { it.optString("type") != "practice" }
        val rows = recent.asReversed().joinToString("") { e ->
            val acc = if (e.isNull("accuracy")) "—" else "${e.opt("accuracy")}%"
            val name = "${e.optString("white")} vs ${e.optString("black")}"
            val eco = e.optString("eco")
            "<tr><td>${e.optString("ts").take(10)}</td><td>$name</td><td>$eco</td><td>$acc</td>" +
                "<td><a href=\"${e.optString("html")}\">打开</a></td></tr>"
        }
        val points = trend.joinToString(",") { (d, a) -> "{\"d\":\"$d\",\"a\":$a}" }
        val html = """
            <!doctype html><html lang="zh"><head><meta charset="utf-8"/>
            <meta name="viewport" content="width=device-width,initial-scale=1"/>
            <title>复盘进度</title>
            <style>
            body{font-family:system-ui,sans-serif;margin:16px;background:#f5f4ef;color:#202c28}
            h1{font-size:1.4rem}table{border-collapse:collapse;width:100%;font-size:14px}
            td,th{border-bottom:1px solid #d9dfd6;padding:8px;text-align:left}
            .muted{color:#65706a;font-size:13px}
            </style></head><body>
            <h1>复盘进度</h1>
            <p class="muted">本地准确率趋势（启发式）。数据保存在本机，不上传。</p>
            <p class="muted">trend=[${points}]</p>
            <table><thead><tr><th>日期</th><th>对局</th><th>开局</th><th>准确率</th><th></th></tr></thead>
            <tbody>$rows</tbody></table>
            <p><a href="index.html">← 返回档案</a></p>
            <script>window.PROGRESS_TREND=[$points];</script>
            </body></html>
        """.trimIndent()
        val out = File(context.filesDir, "chess-reviews/progress.html")
        out.parentFile?.mkdirs()
        out.writeText(html)
    }
}
