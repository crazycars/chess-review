package com.mission9lab.chessreview

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.Spanned
import android.text.method.ScrollingMovementMethod
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.Log
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.mission9lab.chessreview.pipeline.Pipeline
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var pgnInput: TextInputEditText
    private lateinit var colorGroup: MaterialButtonToggleGroup
    private lateinit var status: TextView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var gameInfo: TextView
    private lateinit var gameInfoCard: MaterialCardView
    private lateinit var btnStart: MaterialButton
    private lateinit var thinkLog: TextView
    private lateinit var thinkScroll: ScrollView

    private var panelHasContent = false
    private var lastThinkKind: Pipeline.ThinkKind? = null
    private var proseExtractor = JsonProseExtractor()
    private lateinit var btnToLatest: MaterialButton

    private val pickPgn = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching {
                contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error("无法打开所选文件")
            }.onSuccess { text ->
                pgnInput.setText(text)
                showHeaderPreview(text)
            }.onFailure {
                Toast.makeText(this, getString(R.string.toast_read_fail, it.message), Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Prefs.init(this)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        applySystemBarInsets(findViewById(R.id.root), toolbar)
        tintToolbarMenu(toolbar)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_library -> {
                    startActivity(Intent(this, ReviewActivity::class.java))
                    true
                }
                R.id.action_settings -> {
                    startActivity(Intent(this, SettingsActivity::class.java))
                    true
                }
                else -> false
            }
        }

        pgnInput = findViewById(R.id.pgn_input)
        colorGroup = findViewById(R.id.color_group)
        status = findViewById(R.id.status)
        status.movementMethod = ScrollingMovementMethod()
        progress = findViewById(R.id.progress)
        gameInfo = findViewById(R.id.game_info)
        gameInfoCard = findViewById(R.id.game_info_card)
        btnStart = findViewById(R.id.btn_start)
        thinkLog = findViewById(R.id.think_log)
        thinkScroll = findViewById(R.id.think_scroll)
        btnToLatest = findViewById(R.id.btn_to_latest)
        btnToLatest.setOnClickListener {
            thinkScroll.post { thinkScroll.fullScroll(View.FOCUS_DOWN) }
            btnToLatest.visibility = View.GONE
        }
        thinkScroll.setOnScrollChangeListener { _, _, _, _, _ -> updateToLatestButton() }

        findViewById<MaterialButton>(R.id.btn_pick_file).setOnClickListener {
            pickPgn.launch(arrayOf("application/x-chess-pgn", "application/octet-stream", "text/*", "*/*"))
        }
        btnStart.setOnClickListener { startReview() }

        handleSharedText(intent)
        checkWebViewVersion()
    }

    /** Accept a PGN shared from other apps (ACTION_SEND text/plain), e.g. chess apps or IM. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleSharedText(intent)
    }

    private fun handleSharedText(intent: Intent?) {
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT) ?: return
        if (text.isNotBlank() && looksLikePgn(text)) {
            pgnInput.setText(text)
            showHeaderPreview(text)
            Toast.makeText(this, getString(R.string.toast_shared), Toast.LENGTH_SHORT).show()
        }
    }

    private fun looksLikePgn(text: String): Boolean =
        text.contains("[White ") || text.contains("[Black ") ||
            Regex("""\d+\.\s*[a-hKQRBN][a-h1-8]""").containsMatchIn(text)

    /** Light header preview without Python: show player names so the user can pick their color. */
    private fun showHeaderPreview(text: String) {
        val white = Regex("""\[White\s+"([^"]*)"""").find(text)?.groupValues?.get(1)
        val black = Regex("""\[Black\s+"([^"]*)"""").find(text)?.groupValues?.get(1)
        val date = Regex("""\[Date\s+"([^"]*)"""").find(text)?.groupValues?.get(1)
        if (white != null || black != null) {
            gameInfoCard.visibility = View.VISIBLE
            gameInfo.text = getString(
                R.string.white_black_fmt,
                white ?: "?",
                black ?: "?",
                date?.let { " · $it" } ?: "",
            )
        }
    }

    private fun checkWebViewVersion() {
        runCatching {
            val info = WebViewCompat.getCurrentWebViewPackage(this) ?: return@runCatching
            val major = info.versionName?.substringBefore('.')?.toIntOrNull() ?: return@runCatching
            if (major < 105) {
                status.text = getString(R.string.webview_old, info.versionName)
            }
        }
    }

    private fun startReview() {
        val pgn = pgnInput.text?.toString()?.trim().orEmpty()
        if (pgn.isEmpty()) {
            Toast.makeText(this, getString(R.string.toast_empty_pgn), Toast.LENGTH_SHORT).show()
            return
        }
        val userColor = when (colorGroup.checkedButtonId) {
            R.id.color_white -> "white"
            R.id.color_black -> "black"
            else -> {
                Toast.makeText(this, getString(R.string.toast_pick_color), Toast.LENGTH_SHORT).show()
                return
            }
        }
        if (Prefs.apiKey.isBlank()) {
            Toast.makeText(this, getString(R.string.toast_need_key), Toast.LENGTH_LONG).show()
            startActivity(Intent(this, SettingsActivity::class.java))
            return
        }

        setBusy(true)
        status.text = ""
        clearThinkPanel()
        val pipeline = Pipeline(this)
        lifecycleScope.launch {
            try {
                val result = pipeline.run(
                    pgn,
                    userColor,
                    onStep = { step -> runOnUiThread { status.text = step } },
                    onProgress = { done, total ->
                        runOnUiThread {
                            progress.visibility = View.VISIBLE
                            progress.max = total
                            progress.setProgressCompat(done, true)
                        }
                    },
                    onThinkDelta = { kind, text ->
                        runOnUiThread { appendThink(kind, text) }
                    },
                )
                runOnUiThread {
                    status.text = getString(R.string.done_fmt, result.html.name)
                    clearThinkPanel()
                    startActivity(Intent(this@MainActivity, ReviewActivity::class.java))
                }
            } catch (e: Exception) {
                Log.e("ChessReview", "复盘管线失败", e)
                runOnUiThread { status.text = getString(R.string.failed_fmt, e.message) }
            } finally {
                runOnUiThread { setBusy(false) }
            }
        }
    }

    private fun clearThinkPanel() {
        thinkLog.setText(getString(R.string.ai_process_hint), TextView.BufferType.EDITABLE)
        panelHasContent = false
        lastThinkKind = null
        proseExtractor = JsonProseExtractor()
        btnToLatest.visibility = View.GONE
    }

    /**
     * Renders the AI process into the panel: stage markers in the theme color, raw reasoning
     * as dim text, and — instead of the raw JSON stream — prose extracted on the fly from
     * completed "key": "value" string literals (why/fix/habit/overview/...). Appends are
     * incremental (never replaces the whole buffer) and auto-scroll only follows when the
     * user is already at the bottom.
     */
    private fun appendThink(kind: Pipeline.ThinkKind, text: String) {
        if (text.isEmpty()) return
        if (!panelHasContent) {
            thinkLog.setText("", TextView.BufferType.EDITABLE)
            panelHasContent = true
        }
        val stick = isPinnedToBottom()
        when (kind) {
            Pipeline.ThinkKind.STAGE -> {
                newLineIfNeeded()
                appendStyled("▸ ", colorPrimary(), bold = true, scale = 0.92f)
                appendStyled(text, colorPrimary(), bold = true, scale = 0.92f)
                appendStyled("\n", colorPrimary())
                lastThinkKind = null
            }
            Pipeline.ThinkKind.REASONING -> {
                if (lastThinkKind != Pipeline.ThinkKind.REASONING) {
                    newLineIfNeeded()
                    appendStyled(getString(R.string.think_reasoning_label) + "\n", colorDim(), bold = true)
                }
                appendStyled(text, colorDim())
                lastThinkKind = Pipeline.ThinkKind.REASONING
            }
            Pipeline.ThinkKind.CONTENT -> {
                if (lastThinkKind != Pipeline.ThinkKind.CONTENT) {
                    newLineIfNeeded()
                    appendStyled(getString(R.string.think_writing_label) + "\n", colorPrimary(), bold = true)
                }
                for ((key, value) in proseExtractor.feed(text)) {
                    if (!shouldShowProse(key, value)) continue
                    appendStyled("· ", colorPrimary())
                    labelFor(key)?.let { appendStyled("$it  ", colorInk(), bold = true) }
                    appendStyled(compactProse(value) + "\n", colorInk())
                }
                lastThinkKind = Pipeline.ThinkKind.CONTENT
            }
        }
        trimPanel()
        if (stick) thinkScroll.post { thinkScroll.fullScroll(View.FOCUS_DOWN) }
        updateToLatestButton()
    }

    private fun isPinnedToBottom(): Boolean = !thinkScroll.canScrollVertically(1)

    private fun updateToLatestButton() {
        btnToLatest.visibility = if (panelHasContent && !isPinnedToBottom()) View.VISIBLE else View.GONE
    }

    private fun newLineIfNeeded() {
        val e = thinkLog.editableText
        if (e.isNotEmpty() && e[e.length - 1] != '\n') e.append('\n')
    }

    private fun appendStyled(
        text: String,
        color: Int,
        bold: Boolean = false,
        scale: Float = 1f,
        italic: Boolean = false,
    ) {
        val e = thinkLog.editableText
        val start = e.length
        e.append(text)
        val end = e.length
        val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        e.setSpan(ForegroundColorSpan(color), start, end, flags)
        if (bold) e.setSpan(StyleSpan(Typeface.BOLD), start, end, flags)
        if (italic) e.setSpan(StyleSpan(Typeface.ITALIC), start, end, flags)
        if (scale != 1f) e.setSpan(RelativeSizeSpan(scale), start, end, flags)
    }

    private fun trimPanel() {
        val e = thinkLog.editableText
        if (e.length <= 80_000) return
        var cut = e.length - 60_000
        val nl = e.indexOf('\n', cut)
        if (nl in cut until e.length) cut = nl + 1
        e.delete(0, cut)
    }

    private fun colorPrimary() =
        MaterialColors.getColor(thinkLog, com.google.android.material.R.attr.colorPrimary)

    private fun colorDim() =
        MaterialColors.getColor(thinkLog, com.google.android.material.R.attr.colorOnSurfaceVariant)

    private fun colorInk() =
        MaterialColors.getColor(thinkLog, com.google.android.material.R.attr.colorOnSurface)

    private val proseLabels: Map<String, String> by lazy {
        when (Prefs.resolveLanguage(this)) {
            "zh" -> mapOf(
                "intro" to "总评", "overview" to "整体判断", "strengths" to "好棋", "training" to "练习",
                "notes_prompt" to "笔记提示", "review_guide" to "使用提示", "ending" to "终局",
                "provenance" to "来源说明", "date_note" to "日期说明", "lessons" to "教学点",
                "tag" to "标签", "title" to "标题", "summary" to "概要", "why" to "问题",
                "fix" to "改进", "habit" to "习惯", "hint" to "提示", "feedback" to "备选着法")
            "ja" -> mapOf(
                "intro" to "総評", "overview" to "全体評価", "strengths" to "良かった手", "training" to "練習",
                "notes_prompt" to "メモの問い", "review_guide" to "使い方", "ending" to "終局",
                "provenance" to "根拠", "date_note" to "日付メモ", "lessons" to "キー局面",
                "tag" to "タグ", "title" to "タイトル", "summary" to "概要", "why" to "問題",
                "fix" to "改善", "habit" to "習慣", "hint" to "ヒント", "feedback" to "代替手")
            else -> mapOf(
                "intro" to "Summary", "overview" to "Overview", "strengths" to "Good moves", "training" to "Practice",
                "notes_prompt" to "Notes prompt", "review_guide" to "How to use", "ending" to "Ending",
                "provenance" to "Provenance", "date_note" to "Date note", "lessons" to "Key moment",
                "tag" to "Tag", "title" to "Title", "summary" to "Summary", "why" to "Problem",
                "fix" to "Fix", "habit" to "Habit", "hint" to "Hint", "feedback" to "Alt move")
        }
    }

    private val proseSkipKeys = setOf(
        "archive_date", "timezone", "user_color", "language", "filename_suffix",
        "better", "san", "ply", "actual_plies", "accepted_moves",
    )

    private fun shouldShowProse(key: String?, value: String): Boolean =
        (key == null || key !in proseSkipKeys) && value.length >= 8

    private fun labelFor(key: String?): String? = key?.let { proseLabels[it] ?: it }

    private fun compactProse(value: String): String {
        val flat = value.replace(Regex("\\s+"), " ").trim()
        return if (flat.length > 200) flat.take(200) + "…" else flat
    }

    /**
     * Streams prose out of the review.json being generated: completed "key": "value" string
     * literals become (key, value) pairs. Array elements inherit the array's key
     * (overview/strengths), scalars and not-yet-closed literals are skipped until more
     * chunks arrive.
     */
    private class JsonProseExtractor {
        private val buf = StringBuilder()
        private var lastKey: String? = null

        fun feed(delta: String): List<Pair<String?, String>> {
            buf.append(delta)
            val out = mutableListOf<Pair<String?, String>>()
            var i = skipWs(0)
            while (i < buf.length) {
                val c = buf[i]
                if (c == '"') {
                    val literal = readString(i) ?: break // closing quote not arrived yet
                    val next = skipWs(literal.end)
                    if (next < buf.length && buf[next] == ':') {
                        lastKey = literal.value
                        i = next + 1
                    } else {
                        out.add(lastKey to literal.value)
                        i = literal.end
                    }
                } else {
                    if (c == '{') lastKey = null
                    i++
                }
                i = skipWs(i)
            }
            if (i > 0) buf.delete(0, i)
            return out
        }

        private fun skipWs(from: Int): Int {
            var i = from
            while (i < buf.length && (buf[i] == ' ' || buf[i] == '\n' || buf[i] == '\r' || buf[i] == '\t')) i++
            return i
        }

        private class Literal(val value: String, val end: Int)

        private fun readString(open: Int): Literal? {
            val sb = StringBuilder()
            var i = open + 1
            while (i < buf.length) {
                val c = buf[i]
                if (c == '\\' && i + 1 < buf.length) {
                    when (val e = buf[i + 1]) {
                        'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                        '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                        'u' -> {
                            if (i + 5 >= buf.length) return null
                            sb.append(buf.substring(i + 2, i + 6).toInt(16).toChar())
                            i += 4
                        }
                        else -> sb.append(e)
                    }
                    i += 2
                } else if (c == '"') {
                    return Literal(sb.toString(), i + 1)
                } else {
                    sb.append(c)
                    i++
                }
            }
            return null
        }
    }

    private fun setBusy(busy: Boolean) {
        btnStart.isEnabled = !busy
        btnStart.text = if (busy) getString(R.string.review_in_progress) else getString(R.string.start_review)
        if (!busy) progress.visibility = View.GONE
    }

    private fun tintToolbarMenu(toolbar: MaterialToolbar) {
        val color = ContextCompat.getColor(this, R.color.md_theme_on_primary)
        for (i in 0 until toolbar.menu.size()) {
            toolbar.menu.getItem(i).icon?.mutate()?.setTint(color)
        }
    }
}
