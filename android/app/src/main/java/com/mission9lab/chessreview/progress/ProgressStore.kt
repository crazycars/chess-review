package com.mission9lab.chessreview.progress

import android.content.Context
import com.mission9lab.chessreview.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.Locale

/**
 * Local progress archive: accuracy trends, classification counts, opening stats,
 * practice completion, and interactive cross-game Mistake Drills.
 * Stored as filesDir/progress/history.jsonl (one JSON object per line).
 */
object ProgressStore {
    private val datedHtmlRx = Regex("""^\d{4}-\d{2}-\d{2}_.+\.html$""")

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
        append(
            context,
            JSONObject()
                .put("ts", Instant.now().toString())
                .put("html", if (htmlStem.endsWith(".html")) htmlStem else "$htmlStem.html")
                .put("practice_completed", completed.coerceAtLeast(0))
                .put("practice_total", total.coerceAtLeast(0))
                .put("type", "practice"),
        )
        rewriteSummaryHtml(context)
    }

    fun ensureSummaryHtml(context: Context): File {
        rewriteSummaryHtml(context)
        return File(context.filesDir, "chess-reviews/progress.html")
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

    private fun esc(raw: String): String = buildString(raw.length) {
        for (c in raw) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(c)
            }
        }
    }

    private data class UiStrings(
        val htmlLang: String,
        val title: String,
        val subtitle: String,
        val backLibrary: String,
        val statGames: String,
        val statAvgAcc: String,
        val statPracticed: String,
        val statMistakes: String,
        val drillTitle: String,
        val drillDesc: String,
        val drillStart: String,
        val drillAll: String,
        val drillLoading: String,
        val drillEmpty: String,
        val drillHint: String,
        val drillRetry: String,
        val drillReveal: String,
        val drillNext: String,
        val drillOpenGame: String,
        val drillDoneFmt: String,
        val drillYourTurn: String,
        val drillFound: String,
        val drillPlayedSame: String,
        val drillChecking: String,
        val drillTryOther: String,
        val chartTitle: String,
        val chartEmpty: String,
        val clsTitle: String,
        val clsGood: String,
        val clsInacc: String,
        val clsMistake: String,
        val clsBlunder: String,
        val openingTitle: String,
        val recentTitle: String,
        val colDate: String,
        val colGame: String,
        val colOpening: String,
        val colAcc: String,
        val openBtn: String,
    )

    private fun stringsFor(lang: String): UiStrings = when (lang) {
        "en" -> UiStrings(
            htmlLang = "en",
            title = "Progress & Mistake Drills",
            subtitle = "On-device accuracy trends, opening performance, and spaced practice from your own games.",
            backLibrary = "← Back to archive",
            statGames = "Games reviewed",
            statAvgAcc = "Avg accuracy",
            statPracticed = "Exercises solved",
            statMistakes = "Mistakes in pool",
            drillTitle = "🎯 My Mistake Drills",
            drillDesc = "Randomly draw real positions where you slipped in past games and find a better move.",
            drillStart = "Practice 5 random mistakes",
            drillAll = "Practice unmastered first",
            drillLoading = "Scanning archived games…",
            drillEmpty = "No mistake positions found yet — review a game first!",
            drillHint = "Hint",
            drillRetry = "Retry",
            drillReveal = "Show solution",
            drillNext = "Next puzzle →",
            drillOpenGame = "Open full game ↗",
            drillDoneFmt = "Session complete! Score: {score} / {total} (mastered {mastered} overall).",
            drillYourTurn = "Your turn — tap or drag your piece to play a better move.",
            drillFound = "✓ Solved! ",
            drillPlayedSame = "That was the move played in the game. ",
            drillChecking = "Checking with on-device Stockfish…",
            drillTryOther = "Legal move, but not the demonstrated fix. Try again or tap Show solution.",
            chartTitle = "Accuracy trend (heuristic)",
            chartEmpty = "Review at least 1 game to plot your accuracy curve.",
            clsTitle = "Move quality breakdown",
            clsGood = "Best / Good",
            clsInacc = "Inaccuracy",
            clsMistake = "Mistake",
            clsBlunder = "Blunder / Miss",
            openingTitle = "Top openings played",
            recentTitle = "Recent reviewed games",
            colDate = "Date",
            colGame = "Players",
            colOpening = "Opening",
            colAcc = "Accuracy",
            openBtn = "Open",
        )
        "ja" -> UiStrings(
            htmlLang = "ja",
            title = "上達記録と実戦ミス問題集",
            subtitle = "端末内の精度推移、序盤成績、過去の対局からの復習ドリル（外部送信なし）。",
            backLibrary = "← アーカイブへ戻る",
            statGames = "復習局数",
            statAvgAcc = "平均精度",
            statPracticed = "クリア済み練習",
            statMistakes = "ミス局面プール",
            drillTitle = "🎯 実戦ミス5問ドリル",
            drillDesc = "過去の対局でミスした実際の局面からランダムに出題します。",
            drillStart = "ランダム5問に挑戦",
            drillAll = "未クリア優先で出題",
            drillLoading = "アーカイブ対局を読み込み中…",
            drillEmpty = "ミス局面がまだありません。先に対局をレビューしてください。",
            drillHint = "ヒント",
            drillRetry = "やり直す",
            drillReveal = "解答を見る",
            drillNext = "次の問題 →",
            drillOpenGame = "元の対局を開く ↗",
            drillDoneFmt = "ドリル完了！ スコア：{score} / {total}（累計クリア {mastered} 問）",
            drillYourTurn = "あなたの手番 — 自分の駒をタップまたはドラッグして改善手を指してください。",
            drillFound = "✓ 正解！ ",
            drillPlayedSame = "それは実戦で指した手です。",
            drillChecking = "端末内エンジンで検証中…",
            drillTryOther = "合法手ですが推奨手ではありません。やり直すか解答を確認してください。",
            chartTitle = "精度推移（推定指標）",
            chartEmpty = "対局を復習するとここに精度グラフが表示されます。",
            clsTitle = "着手評価の内訳",
            clsGood = "最善・好手",
            clsInacc = "疑問手",
            clsMistake = "悪手",
            clsBlunder = "大悪手・見逃し",
            openingTitle = "よく指すオープニング",
            recentTitle = "最近のレビュー対局",
            colDate = "日付",
            colGame = "対局",
            colOpening = "序盤",
            colAcc = "精度",
            openBtn = "開く",
        )
        else -> UiStrings(
            htmlLang = "zh-CN",
            title = "复盘进度与实战错题本",
            subtitle = "本机离线统计准确率曲线、常见失误分布，并从你的真实败招中抽题复健（数据不上传）。",
            backLibrary = "← 返回复盘档案",
            statGames = "累计复盘",
            statAvgAcc = "平均准确率",
            statPracticed = "已攻克练习",
            statMistakes = "错题池局面",
            drillTitle = "🎯 我的实战错题闯关",
            drillDesc = "自动汇总你历史对局中的失误与漏算局面，每次随机抽 5 道重走关键一步。",
            drillStart = "随机抽 5 题开练",
            drillAll = "优先抽未掌握错题",
            drillLoading = "正在扫描本地复盘档案…",
            drillEmpty = "当前还没有可练习的失误局面，先去复盘一盘实战吧！",
            drillHint = "给我提示",
            drillRetry = "重新试走",
            drillReveal = "查看正解",
            drillNext = "下一题 →",
            drillOpenGame = "打开原对局 ↗",
            drillDoneFmt = "本轮闯关完成！答对 {score} / {total} 题（累计已掌握 {mastered} 道实战错题）。",
            drillYourTurn = "轮到你走：点击或拖拽己方棋子，找出更好的那一手。",
            drillFound = "✓ 找到了！",
            drillPlayedSame = "这正是你当时的实战走法。",
            drillChecking = "正在用本机 Stockfish 复核这步…",
            drillTryOther = "这是合法走法，但不是本局示范。可重新试走或点“查看正解”。",
            chartTitle = "准确率趋势（本机启发式评估）",
            chartEmpty = "完成至少 1 盘复盘后，这里会自动绘制准确率折线图。",
            clsTitle = "走法质量分布",
            clsGood = "好棋 / 最佳",
            clsInacc = "欠妥 (?!)",
            clsMistake = "失误 (?)",
            clsBlunder = "大漏 / 错失 (??)",
            openingTitle = "常见开局表现",
            recentTitle = "最近复盘记录",
            colDate = "日期",
            colGame = "对局双方",
            colOpening = "开局",
            colAcc = "准确率",
            openBtn = "打开",
        )
    }

    private fun buildTrendSvg(points: List<Pair<String, Double>>, emptyText: String): String {
        if (points.isEmpty()) {
            return """<p class="muted" style="margin:8px 0 0">${esc(emptyText)}</p>"""
        }
        val w = 600.0
        val h = 156.0
        val padL = 36.0
        val padR = 16.0
        val padT = 18.0
        val padB = 26.0
        val plotW = w - padL - padR
        val plotH = h - padT - padB
        val avg = points.map { it.second }.average()
        fun yOf(acc: Double): Double = padT + (1.0 - (acc.coerceIn(0.0, 100.0) / 100.0)) * plotH
        fun xOf(idx: Int): Double = if (points.size == 1) padL + plotW / 2.0 else padL + idx.toDouble() / (points.size - 1) * plotW

        val coords = points.mapIndexed { idx, (_, acc) -> xOf(idx) to yOf(acc) }
        val linePath = coords.mapIndexed { i, (x, y) ->
            (if (i == 0) "M" else "L") + String.format(Locale.US, "%.1f,%.1f", x, y)
        }.joinToString(" ")
        val areaPath = if (coords.size >= 2) {
            "$linePath L${String.format(Locale.US, "%.1f,%.1f", coords.last().first, padT + plotH)} " +
                "L${String.format(Locale.US, "%.1f,%.1f", coords.first().first, padT + plotH)} Z"
        } else ""
        val avgY = String.format(Locale.US, "%.1f", yOf(avg))
        val dots = coords.mapIndexed { idx, (x, y) ->
            val (d, a) = points[idx]
            """<circle cx="${String.format(Locale.US, "%.1f", x)}" cy="${String.format(Locale.US, "%.1f", y)}" r="4" class="pt"><title>${esc(d)}: ${String.format(Locale.US, "%.1f%%", a)}</title></circle>"""
        }.joinToString("")
        val firstDate = esc(points.first().first)
        val lastDate = esc(points.last().first)

        return """
            <svg viewBox="0 0 600 156" class="trend-svg" role="img" aria-label="Accuracy chart">
              <line x1="$padL" y1="${String.format(Locale.US, "%.1f", yOf(100.0))}" x2="${w - padR}" y2="${String.format(Locale.US, "%.1f", yOf(100.0))}" class="grid"/>
              <line x1="$padL" y1="${String.format(Locale.US, "%.1f", yOf(50.0))}" x2="${w - padR}" y2="${String.format(Locale.US, "%.1f", yOf(50.0))}" class="grid"/>
              <line x1="$padL" y1="${String.format(Locale.US, "%.1f", yOf(0.0))}" x2="${w - padR}" y2="${String.format(Locale.US, "%.1f", yOf(0.0))}" class="grid"/>
              <line x1="$padL" y1="$avgY" x2="${w - padR}" y2="$avgY" class="avg-line"/>
              <text x="4" y="${String.format(Locale.US, "%.1f", yOf(100.0) + 4)}" class="axis">100%</text>
              <text x="8" y="${String.format(Locale.US, "%.1f", yOf(50.0) + 4)}" class="axis">50%</text>
              <text x="$padL" y="150" class="axis">$firstDate</text>
              <text x="${w - padR}" y="150" text-anchor="end" class="axis">$lastDate</text>
              ${if (areaPath.isNotEmpty()) """<path d="$areaPath" class="trend-area"/>""" else ""}
              <path d="$linePath" class="trend-line"/>
              $dots
            </svg>
        """.trimIndent()
    }

    private fun rewriteSummaryHtml(context: Context) {
        Prefs.init(context)
        val lang = Prefs.resolveLanguage(context)
        val s = stringsFor(lang)
        val reviewsDir = File(context.filesDir, "chess-reviews").apply { mkdirs() }
        val archiveFiles = reviewsDir.listFiles()
            ?.filter { it.isFile && datedHtmlRx.matches(it.name) }
            ?.sortedByDescending { it.name }
            ?.map { it.name }
            .orEmpty()
        val existingSet = archiveFiles.toSet()

        val allEntries = recent(context, 200)
        val practiceByHtml = LinkedHashMap<String, Pair<Int, Int>>()
        val gameByHtml = LinkedHashMap<String, JSONObject>()
        for (e in allEntries) {
            val h = e.optString("html")
            if (h.isBlank()) continue
            if (e.optString("type") == "practice") {
                val prev = practiceByHtml[h]
                val comp = maxOf(prev?.first ?: 0, e.optInt("practice_completed", 0))
                val tot = maxOf(prev?.second ?: 0, e.optInt("practice_total", 0))
                practiceByHtml[h] = comp to tot
            } else if (existingSet.isEmpty() || h in existingSet) {
                gameByHtml[h] = e
            }
        }

        val gameRecords = gameByHtml.values.toList()
        val trend = gameRecords.mapNotNull {
            val acc = it.optDouble("accuracy", Double.NaN)
            if (acc.isNaN()) null else it.optString("ts").take(10) to acc
        }
        val totalGames = maxOf(archiveFiles.size, gameRecords.size)
        val avgAccText = if (trend.isNotEmpty()) {
            String.format(Locale.US, "%.1f%%", trend.map { it.second }.average())
        } else "—"
        val solvedTotal = practiceByHtml.values.sumOf { it.first }

        var goodMoves = 0
        var inaccMoves = 0
        var mistakeMoves = 0
        var blunderMoves = 0
        val openingStats = LinkedHashMap<String, MutableList<Double>>()
        for (g in gameRecords) {
            g.optJSONObject("classification_counts")?.let { cc ->
                goodMoves += cc.optInt("best") + cc.optInt("excellent") + cc.optInt("good") + cc.optInt("book")
                inaccMoves += cc.optInt("inaccuracy")
                mistakeMoves += cc.optInt("mistake")
                blunderMoves += cc.optInt("blunder") + cc.optInt("miss")
            }
            val eco = g.optString("eco").trim()
            val opName = g.optString("opening").trim()
            val key = listOf(eco, opName).filter { it.isNotEmpty() }.joinToString(" · ")
            if (key.isNotEmpty()) {
                val list = openingStats.getOrPut(key) { mutableListOf() }
                val acc = g.optDouble("accuracy", Double.NaN)
                if (!acc.isNaN()) list.add(acc)
            }
        }
        val totalClassified = (goodMoves + inaccMoves + mistakeMoves + blunderMoves).coerceAtLeast(1)

        val openingRowsHtml = openingStats.entries
            .sortedByDescending { it.value.size }
            .take(6)
            .joinToString("") { (op, accs) ->
                val avg = if (accs.isNotEmpty()) String.format(Locale.US, "%.1f%%", accs.average()) else "—"
                "<tr><td>${esc(op)}</td><td>${accs.size}</td><td>$avg</td></tr>"
            }

        val recentRowsHtml = gameRecords.asReversed().take(25).joinToString("") { e ->
            val acc = if (e.isNull("accuracy")) "—" else "${esc(e.opt("accuracy")?.toString().orEmpty())}%"
            val w = e.optString("white", "?").ifBlank { "?" }
            val b = e.optString("black", "?").ifBlank { "?" }
            val eco = listOf(e.optString("eco"), e.optString("opening")).filter { it.isNotBlank() }.joinToString(" ")
            val htmlName = e.optString("html")
            val linkCell = if (htmlName.isNotBlank() && htmlName in existingSet) {
                """<a class="btn-link" href="${esc(htmlName)}">${esc(s.openBtn)}</a>"""
            } else ""
            "<tr><td>${esc(e.optString("ts").take(10))}</td><td>${esc("$w vs $b")}</td><td>${esc(eco.ifBlank { "—" })}</td><td>$acc</td><td>$linkCell</td></tr>"
        }

        val pointsJson = JSONArray().apply {
            for ((d, a) in trend) put(JSONObject().put("d", d).put("a", a))
        }.toString()
        val filesJson = JSONArray(archiveFiles).toString()
        val i18nJson = JSONObject()
            .put("loading", s.drillLoading)
            .put("empty", s.drillEmpty)
            .put("yourTurn", s.drillYourTurn)
            .put("found", s.drillFound)
            .put("playedSame", s.drillPlayedSame)
            .put("checking", s.drillChecking)
            .put("tryOther", s.drillTryOther)
            .put("doneFmt", s.drillDoneFmt)
            .put("openGame", s.drillOpenGame)
            .toString()

        val clsSection = if (goodMoves + inaccMoves + mistakeMoves + blunderMoves > 0) {
            fun pct(v: Int) = String.format(Locale.US, "%.1f", v * 100.0 / totalClassified)
            """
            <section class="card">
              <h2>${esc(s.clsTitle)}</h2>
              <div class="bar-stack">
                <span style="width:${pct(goodMoves)}%;background:#235c45"></span>
                <span style="width:${pct(inaccMoves)}%;background:#d99b26"></span>
                <span style="width:${pct(mistakeMoves)}%;background:#cf6a3c"></span>
                <span style="width:${pct(blunderMoves)}%;background:#a64435"></span>
              </div>
              <div class="legend">
                <span><i style="background:#235c45"></i>${esc(s.clsGood)} ($goodMoves)</span>
                <span><i style="background:#d99b26"></i>${esc(s.clsInacc)} ($inaccMoves)</span>
                <span><i style="background:#cf6a3c"></i>${esc(s.clsMistake)} ($mistakeMoves)</span>
                <span><i style="background:#a64435"></i>${esc(s.clsBlunder)} ($blunderMoves)</span>
              </div>
            </section>
            """.trimIndent()
        } else ""

        val openingSection = if (openingRowsHtml.isNotEmpty()) {
            """
            <section class="card">
              <h2>${esc(s.openingTitle)}</h2>
              <div class="table-wrap">
                <table>
                  <thead><tr><th>${esc(s.colOpening)}</th><th>#</th><th>${esc(s.colAcc)}</th></tr></thead>
                  <tbody>$openingRowsHtml</tbody>
                </table>
              </div>
            </section>
            """.trimIndent()
        } else ""

        val html = """
<!doctype html>
<html lang="${esc(s.htmlLang)}">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1"/>
<title>${esc(s.title)}</title>
<style>
:root{color-scheme:light dark;--paper:#f5f4ef;--panel:#ffffff;--ink:#202c28;--muted:#65706a;--green:#235c45;--soft:#e4eee6;--red:#a64435;--line:#d9dfd6;--light:#eee9da;--dark:#759280}
@media(prefers-color-scheme:dark){:root{--paper:#141a17;--panel:#1b231f;--ink:#e5ece7;--muted:#95a59b;--green:#4ca982;--soft:#1f352b;--red:#e0705f;--line:#28342e;--light:#d8d3c3;--dark:#5d7a68}}
*{box-sizing:border-box}body{font-family:-apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",system-ui,sans-serif;margin:0;padding:18px 16px 40px;background:var(--paper);color:var(--ink);line-height:1.6}
.wrap{max-width:960px;margin:auto}a{color:var(--green);text-decoration:none}a:hover{text-decoration:underline}
.top-nav{display:flex;justify-content:space-between;align-items:center;margin-bottom:12px;font-size:14px;font-weight:600}
h1{font-size:clamp(22px,4vw,30px);margin:4px 0 6px;letter-spacing:-.02em}h2{font-size:17px;margin:0 0 12px}
.muted{color:var(--muted);font-size:13.5px;margin:0}
.kpis{display:grid;grid-template-columns:repeat(4,1fr);gap:10px;margin:18px 0}
@media(max-width:640px){.kpis{grid-template-columns:repeat(2,1fr)}}
.kpi{background:var(--panel);border:1px solid var(--line);border-radius:10px;padding:12px 14px}
.kpi strong{display:block;font-size:22px;font-variant-numeric:tabular-nums;color:var(--green)}
.kpi span{font-size:12px;color:var(--muted)}
.card{background:var(--panel);border:1px solid var(--line);border-radius:12px;padding:16px 18px;margin-bottom:16px}
button{font:inherit;font-size:13.5px;padding:8px 14px;border-radius:8px;border:1px solid var(--line);background:var(--panel);color:var(--ink);cursor:pointer;min-height:40px;touch-action:manipulation}
button.primary{background:var(--green);color:#fff;border-color:var(--green);font-weight:600}
button:disabled{opacity:.45;cursor:default}
.trend-svg{width:100%;height:auto;display:block;margin-top:6px}
.trend-svg .grid{stroke:var(--line);stroke-width:1}.trend-svg .avg-line{stroke:var(--muted);stroke-width:1;stroke-dasharray:4 4}
.trend-svg .trend-area{fill:var(--soft);opacity:.65}.trend-svg .trend-line{fill:none;stroke:var(--green);stroke-width:2.4}
.trend-svg .pt{fill:var(--green)}.trend-svg .axis{fill:var(--muted);font-size:11px}
.bar-stack{display:flex;height:12px;border-radius:6px;overflow:hidden;background:var(--line);margin-bottom:10px}
.legend{display:flex;flex-wrap:wrap;gap:8px 16px;font-size:12.5px;color:var(--muted)}
.legend i{display:inline-block;width:10px;height:10px;border-radius:2px;margin-right:5px;vertical-align:middle}
.table-wrap{overflow-x:auto}table{border-collapse:collapse;width:100%;font-size:13.5px}
td,th{border-bottom:1px solid var(--line);padding:9px 8px;text-align:left}th{color:var(--muted);font-weight:600;font-size:12px}
.btn-link{font-weight:600;white-space:nowrap}
.drill-actions{display:flex;flex-wrap:wrap;gap:8px;margin-top:12px;align-items:center}
.drill-arena{display:grid;grid-template-columns:minmax(0,360px) minmax(0,1fr);gap:18px;margin-top:14px;align-items:start}
@media(max-width:700px){.drill-arena{grid-template-columns:1fr}}
.board-wrap{position:relative;aspect-ratio:1;max-width:360px;width:100%;border:1px solid #617d6b;margin:auto}
.board{display:grid;grid-template-columns:repeat(8,1fr);width:100%;height:100%;touch-action:none}
.sq{position:relative;border:0;border-radius:0;padding:0;min-height:0;aspect-ratio:1;display:grid;place-items:center;background:var(--light)!important}
.sq.dark{background:var(--dark)!important}
.sq.last::after{content:"";position:absolute;inset:0;background:#eed55e75;pointer-events:none}
.sq.sel::after{content:"";position:absolute;inset:0;box-shadow:inset 0 0 0 4px #edc249;pointer-events:none}
.sq.legal::before{content:"";position:absolute;width:24%;height:24%;border-radius:50%;background:#294f3990;z-index:3;pointer-events:none}
.sq img{width:87%;height:87%;pointer-events:none;z-index:2}
.arrows{position:absolute;inset:0;width:100%;height:100%;pointer-events:none;z-index:4}
.drill-meta{font-size:12.5px;color:var(--muted);margin-bottom:6px}
.drill-feedback{padding:12px 14px;border-radius:8px;background:var(--soft);margin:10px 0;font-size:14px}
.drill-feedback.bad{background:#a644351f}
[hidden]{display:none!important}
</style>
</head>
<body>
<div class="wrap">
  <nav class="top-nav"><a href="index.html">${esc(s.backLibrary)}</a></nav>
  <h1>${esc(s.title)}</h1>
  <p class="muted">${esc(s.subtitle)}</p>

  <div class="kpis">
    <div class="kpi"><strong>$totalGames</strong><span>${esc(s.statGames)}</span></div>
    <div class="kpi"><strong>$avgAccText</strong><span>${esc(s.statAvgAcc)}</span></div>
    <div class="kpi"><strong id="kpi-solved">$solvedTotal</strong><span>${esc(s.statPracticed)}</span></div>
    <div class="kpi"><strong id="kpi-pool">…</strong><span>${esc(s.statMistakes)}</span></div>
  </div>

  <section class="card" id="drills">
    <h2>${esc(s.drillTitle)}</h2>
    <p class="muted" id="drill-status">${esc(s.drillDesc)}</p>
    <div class="drill-actions">
      <button class="primary" id="btn-start-drill" disabled>${esc(s.drillStart)}</button>
      <label class="muted" style="display:inline-flex;align-items:center;gap:6px"><input type="checkbox" id="prefer-unmastered" checked/>${esc(s.drillAll)}</label>
    </div>
    <div id="drill-stage" class="drill-arena" hidden>
      <div class="board-wrap"><div id="drill-board" class="board"></div><svg id="drill-arrows" class="arrows" viewBox="0 0 800 800"></svg></div>
      <div>
        <div class="drill-meta" id="drill-progress"></div>
        <h3 id="drill-title" style="margin:4px 0 8px;font-size:16px"></h3>
        <div id="drill-feedback" class="drill-feedback"></div>
        <div id="drill-promo" class="drill-actions" hidden></div>
        <div class="drill-actions">
          <button id="btn-drill-hint">${esc(s.drillHint)}</button>
          <button id="btn-drill-retry">${esc(s.drillRetry)}</button>
          <button id="btn-drill-reveal">${esc(s.drillReveal)}</button>
          <button class="primary" id="btn-drill-next" hidden>${esc(s.drillNext)}</button>
        </div>
        <p style="margin:12px 0 0;font-size:13px"><a id="drill-game-link" href="index.html">${esc(s.drillOpenGame)}</a></p>
      </div>
    </div>
  </section>

  <section class="card">
    <h2>${esc(s.chartTitle)}</h2>
    ${buildTrendSvg(trend, s.chartEmpty)}
  </section>

  $clsSection
  $openingSection

  <section class="card">
    <h2>${esc(s.recentTitle)}</h2>
    <div class="table-wrap">
      <table>
        <thead><tr><th>${esc(s.colDate)}</th><th>${esc(s.colGame)}</th><th>${esc(s.colOpening)}</th><th>${esc(s.colAcc)}</th><th></th></tr></thead>
        <tbody>$recentRowsHtml</tbody>
      </table>
    </div>
  </section>
</div>
<script>
window.PROGRESS_TREND=$pointsJson;
(()=>{
 const FILES=$filesJson,I18N=$i18nJson,$=id=>document.getElementById(id);
 let pool=[],piecesMap=null,queue=[],qIdx=0,score=0,sel=null,solvedCurrent=false,hinted=false,evalSeq=0;
 const masteredKey='chess-drill-mastered-v1';
 function getMastered(){try{return new Set(JSON.parse(localStorage.getItem(masteredKey)||'[]'))}catch{return new Set()}}
 function addMastered(id){try{const s=getMastered();s.add(id);localStorage.setItem(masteredKey,JSON.stringify([...s]));return s.size}catch{return 0}}
 let actx=null;
 function beep(f1,f2,ms){try{actx=actx||new(window.AudioContext||window.webkitAudioContext)();const o=actx.createOscillator(),g=actx.createGain();o.frequency.setValueAtTime(f1,actx.currentTime);o.frequency.exponentialRampToValueAtTime(f2,actx.currentTime+ms/1000);g.gain.setValueAtTime(.12,actx.currentTime);g.gain.exponentialRampToValueAtTime(.001,actx.currentTime+ms/1000);o.connect(g);g.connect(actx.destination);o.start();o.stop(actx.currentTime+ms/1000)}catch{}}
 function squareMap(fen){const m={};fen.split(' ')[0].split('/').forEach((row,r)=>{let f=0;for(const c of row){if(/[1-8]/.test(c))f+=Number(c);else{m[String.fromCharCode(97+f)+(8-r)]=c;f++}}});return m}
 function xy(sq,flip){let f=sq.charCodeAt(0)-97,r=8-Number(sq[1]);if(flip){f=7-f;r=7-r}return[(f+.5)*100,(r+.5)*100]}
 async function loadPool(){
  if(!FILES.length){$('kpi-pool').textContent='0';$('drill-status').textContent=I18N.empty;return}
  $('drill-status').textContent=I18N.loading;
  for(const file of FILES.slice(0,40)){
   try{
    const txt=await (await fetch(encodeURI(file))).text();
    const marker='const DATA=';const pos=txt.indexOf(marker);if(pos<0)continue;
    let end=txt.indexOf(';\n(()=>',pos);if(end<0)end=txt.indexOf(';\r\n(()=>',pos);if(end<0)continue;
    const data=JSON.parse(txt.slice(pos+marker.length,end));
    if(!piecesMap&&data.pieces){piecesMap=Object.fromEntries(Object.entries(data.pieces).map(([k,v])=>[k,'data:image/svg+xml;charset=utf-8,'+encodeURIComponent(v)]))}
    for(const l of (data.lessons||[])){
     if(l.positive)continue;
     pool.push({uid:file+'#'+l.ply,file,stem:data.meta.stem,date:data.meta.date,white:data.meta.white,black:data.meta.black,userColor:data.meta.user_color,lesson:l});
    }
   }catch{}
  }
  $('kpi-pool').textContent=String(pool.length);
  const mSize=getMastered().size;if(mSize>Number($('kpi-solved').textContent||0))$('kpi-solved').textContent=String(mSize);
  if(!pool.length){$('drill-status').textContent=I18N.empty;return}
  $('btn-start-drill').disabled=false;
  $('drill-status').textContent='${esc(s.drillDesc)}';
  if(location.hash==='#drills')startSession();
 }
 function shuffle(a){const b=[...a];for(let i=b.length-1;i>0;i--){const j=Math.floor(Math.random()*(i+1));[b[i],b[j]]=[b[j],b[i]]}return b}
 function startSession(){
  if(!pool.length)return;
  const mast=getMastered(),prefer=$('prefer-unmastered').checked;
  const fresh=prefer?shuffle(pool.filter(x=>!mast.has(x.uid))):[];
  const rest=prefer?shuffle(pool.filter(x=>mast.has(x.uid))):shuffle(pool);
  queue=[...fresh,...rest].slice(0,5);qIdx=0;score=0;
  $('drill-stage').hidden=false;loadItem();
 }
 function cur(){return queue[qIdx]}
 function renderBoard(stateOverride,arrowUci){
  const item=cur(),l=item.lesson,flip=item.userColor==='black',st=stateOverride||l.actualStates[0],map=squareMap(st.fen);
  const legal=sel&&!solvedCurrent?l.legal.filter(m=>m.uci.startsWith(sel)).map(m=>m.uci.slice(2,4)):[];
  const frag=document.createDocumentFragment();
  for(let r=0;r<8;r++)for(let f=0;f<8;f++){
   const file=flip?7-f:f,rank=flip?r+1:8-r,sq=String.fromCharCode(97+file)+rank,p=map[sq];
   const b=document.createElement('button');b.type='button';b.dataset.sq=sq;
   b.className='sq'+((file+rank)%2===1?' dark':'')+((st.from===sq||st.to===sq)?' last':'')+(sel===sq?' sel':'')+(legal.includes(sq)?' legal':'');
   if(p&&piecesMap&&piecesMap[p]){const img=document.createElement('img');img.src=piecesMap[p];img.alt='';b.append(img)}
   b.onclick=()=>tapSq(sq);frag.append(b);
  }
  $('drill-board').replaceChildren(frag);
  if(arrowUci){const [x1,y1]=xy(arrowUci.slice(0,2),flip),[x2,y2]=xy(arrowUci.slice(2,4),flip);$('drill-arrows').innerHTML='<defs><marker id="ah" markerWidth="4" markerHeight="4" refX="2.8" refY="2" orient="auto"><path d="M0,0 L4,2 L0,4 Z" fill="#235c45"/></marker></defs><path d="M'+x1+','+y1+' L'+x2+','+y2+'" stroke="#235c45" stroke-width="12" stroke-linecap="round" opacity=".85" marker-end="url(#ah)"/>'}else{$('drill-arrows').innerHTML=''}
 }
 function loadItem(){
  sel=null;solvedCurrent=false;hinted=false;$('drill-promo').hidden=true;$('btn-drill-next').hidden=true;
  const item=cur(),l=item.lesson;
  $('drill-progress').textContent=(qIdx+1)+' / '+queue.length+' · '+item.date+' · '+item.white+' vs '+item.black;
  $('drill-title').textContent='#'+l.number+' · '+l.title;
  $('drill-feedback').className='drill-feedback';$('drill-feedback').textContent=I18N.yourTurn;
  $('drill-game-link').href=encodeURI(item.file);
  renderBoard();
 }
 window.__onNativeMoveEval=(id,good,msg)=>{
  if(id!==evalSeq||!cur())return;
  $('drill-feedback').textContent=msg;$('drill-feedback').className='drill-feedback'+(good?'':' bad');
  if(good&&!solvedCurrent){solvedCurrent=true;score++;beep(523,659,130);const mCount=addMastered(cur().uid);if(window.ChessApp&&ChessApp.recordPractice)ChessApp.recordPractice(cur().stem,1,1);$('kpi-solved').textContent=String(Math.max(mCount,Number($('kpi-solved').textContent||0)));$('btn-drill-next').hidden=false}
 };
 function tryCandidate(m){
  $('drill-promo').hidden=true;sel=null;const item=cur(),l=item.lesson,acc=l.accepted[m.uci],rid=++evalSeq;
  renderBoard(m.state);
  if(acc){if(!solvedCurrent){solvedCurrent=true;score++;const mCount=addMastered(item.uid);if(window.ChessApp&&ChessApp.recordPractice)ChessApp.recordPractice(item.stem,1,1);$('kpi-solved').textContent=String(Math.max(mCount,Number($('kpi-solved').textContent||0)))}beep(523,659,130);if(window.ChessApp&&ChessApp.haptic)ChessApp.haptic('success');$('drill-feedback').className='drill-feedback';$('drill-feedback').textContent=I18N.found+m.san+' — '+acc+' ('+l.habit+')';$('btn-drill-next').hidden=false;return}
  beep(190,100,55);if(window.ChessApp&&ChessApp.haptic)ChessApp.haptic('tick');
  if(m.san===l.played){$('drill-feedback').className='drill-feedback bad';$('drill-feedback').textContent=I18N.playedSame+l.why;return}
  if(window.ChessApp&&ChessApp.checkPracticeMoveAsync){$('drill-feedback').className='drill-feedback';$('drill-feedback').textContent=I18N.checking;ChessApp.checkPracticeMoveAsync(rid,l.actualStates[0].fen,l.bestUci,m.uci,m.state.fen,document.documentElement.lang||'zh');return}
  $('drill-feedback').className='drill-feedback bad';$('drill-feedback').textContent=I18N.tryOther;
 }
 function tapSq(sq){
  if(solvedCurrent)return;const item=cur(),l=item.lesson,map=squareMap(l.actualStates[0].fen),p=map[sq];
  if(sel){
   const cands=l.legal.filter(m=>m.uci.slice(0,4)===sel+sq);
   if(cands.length===1){tryCandidate(cands[0]);return}
   if(cands.length>1){$('drill-promo').hidden=false;$('drill-promo').replaceChildren();for(const c of cands){const b=document.createElement('button');b.textContent=c.san;b.onclick=()=>tryCandidate(c);$('drill-promo').append(b)}return}
  }
  const own=p&&(item.userColor==='white'?p===p.toUpperCase():p===p.toLowerCase());
  sel=own?(sel===sq?null:sq):null;if(sel)beep(220,150,35);renderBoard(null,hinted?l.bestUci:null);
 }
 $('btn-start-drill').onclick=startSession;
 $('btn-drill-hint').onclick=()=>{if(!cur())return;hinted=true;$('drill-feedback').textContent=cur().lesson.hint;renderBoard(null,cur().lesson.bestUci)};
 $('btn-drill-retry').onclick=()=>{if(!cur())return;loadItem()};
 $('btn-drill-reveal').onclick=()=>{if(!cur())return;const l=cur().lesson;solvedCurrent=true;$('drill-feedback').className='drill-feedback';$('drill-feedback').textContent=l.better[0]+' — '+l.fix;$('btn-drill-next').hidden=false;renderBoard(l.betterStates[1],l.bestUci)};
 $('btn-drill-next').onclick=()=>{if(qIdx+1<queue.length){qIdx++;loadItem()}else{$('btn-drill-next').hidden=true;$('drill-feedback').className='drill-feedback';$('drill-feedback').textContent=I18N.doneFmt.replace('{score}',score).replace('{total}',queue.length).replace('{mastered}',getMastered().size)}};
 loadPool();
})();
</script>
</body>
</html>
        """.trimIndent()
        val out = File(reviewsDir, "progress.html")
        out.writeText(html, Charsets.UTF_8)
    }
}
