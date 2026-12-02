package com.mission9lab.chessreview

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.HapticFeedbackConstants
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebSettings
import android.view.ViewGroup
import android.util.AtomicFile
import java.security.MessageDigest
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewAssetLoader
import com.google.android.material.appbar.MaterialToolbar
import com.mission9lab.chessreview.engine.EnginePack
import com.mission9lab.chessreview.engine.UciEngine
import com.mission9lab.chessreview.tasks.ReviewTasks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Renders the generated library/review HTML from filesDir/chess-reviews through
 * WebViewAssetLoader (https://appassets.androidplatform.net). loadDataWithBaseURL is not used:
 * library HTML embeds every review and easily exceeds WebView data-URL limits.
 */
class ReviewActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private val practiceEvalMutex = Mutex()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_review)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        applySystemBarInsets(findViewById(R.id.root), toolbar)
        val color = ContextCompat.getColor(this, R.color.md_theme_on_primary)
        for (i in 0 until toolbar.menu.size()) {
            toolbar.menu.getItem(i).icon?.mutate()?.setTint(color)
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (::webView.isInitialized && webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })
        toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_all_reviews -> {
                    webView.loadUrl("https://appassets.androidplatform.net/chess-reviews/index.html")
                    true
                }
                R.id.action_share -> {
                    shareReview()
                    true
                }
                R.id.action_delete_review -> {
                    deleteCurrentReview()
                    true
                }
                else -> false
            }
        }

        webView = findViewById(R.id.webview)

        val reviewsDir = File(filesDir, "chess-reviews")
        val index = File(reviewsDir, "index.html")
        val requestedName = intent?.getStringExtra(EXTRA_GAME_HTML)
            ?.takeIf { it.endsWith(".html") && !it.contains('/') && !it.contains('\\') }
        val requestedFile = requestedName?.let { File(reviewsDir, it) }?.takeIf { it.isFile }
        if (requestedFile == null && !index.isFile) {
            Toast.makeText(this, getString(R.string.no_reviews_yet), Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val initialTarget = requestedFile?.name ?: "index.html"
        toolbar.menu.findItem(R.id.action_all_reviews)?.isVisible = initialTarget != "index.html" && index.isFile

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/chess-reviews/") { path ->
                // WebView sends subresource URLs percent-encoded (e.g. Chinese filenames);
                // decode before matching the file on disk, and keep requests inside the dir.
                val decoded = android.net.Uri.decode(path)
                val base = reviewsDir.canonicalFile
                val target = File(reviewsDir, decoded).canonicalFile
                if (target.path.startsWith(base.path + File.separator)) serve(target) else null
            }
            .build()

        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true // review notes use localStorage
        webView.settings.allowFileAccess = false
        webView.settings.allowContentAccess = false
        webView.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        // blob: <a download> clicks are silently dropped by WebView; expose a native saver
        // to the pages so their download buttons work inside the app.
        webView.addJavascriptInterface(WebSaver(), "ChessApp")
        webView.webViewClient = object : WebViewClient() {
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                toolbar.menu.findItem(R.id.action_delete_review)?.isVisible = currentGameStem() != null
            }

            override fun onPageFinished(view: WebView, url: String) {
                val cleanUrl = url.substringBefore('#').substringBefore('?')
                val isLibrary = cleanUrl.endsWith("/index.html")
                toolbar.menu.findItem(R.id.action_all_reviews)?.isVisible = !isLibrary && index.isFile
                toolbar.menu.findItem(R.id.action_delete_review)?.isVisible = currentGameStem() != null
                toolbar.title = if (isLibrary) {
                    getString(R.string.open_library)
                } else {
                    view.title?.takeIf { it.isNotBlank() && !it.startsWith("https://") } ?: getString(R.string.open_library)
                }
                // Old generated pages use the same origin and note-key prefix. Copy their
                // existing notes as well, without importing cookies or unrelated WebView data.
                view.evaluateJavascript("""
                    (function(){try{for(var i=0;i<localStorage.length;i++){
                      var k=localStorage.key(i);if(k&&k.indexOf('chess-review-')===0)
                        ChessApp.saveNote(k,localStorage.getItem(k)||'');
                    }}catch(e){}})();
                """.trimIndent(), null)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.url.scheme != "https" || request.url.host != "appassets.androidplatform.net"

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url) ?: WebResourceResponse(
                    "text/plain", "utf-8", 404, "Not found", emptyMap(), "".byteInputStream(),
                )

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
                Toast.makeText(this@ReviewActivity, R.string.review_reload, Toast.LENGTH_LONG).show()
                finish()
                return true
            }
        }
        webView.loadUrl("https://appassets.androidplatform.net/chess-reviews/${android.net.Uri.encode(initialTarget)}")
    }

    /** JS bridge: pages call ChessApp.download(name, content) instead of blob downloads.
     *  Returns synchronously so the page can show feedback on the button itself — toasts
     *  alone are unreliable (ColorOS suppresses them without notification permission). */
    private inner class WebSaver {
        private fun noteFile(key: String): File {
            require(key.length <= 512)
            val name = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
            return File(filesDir, "notes/$name.txt")
        }
        @JavascriptInterface
        fun loadNote(key: String): String = runCatching {
            val file = noteFile(key)
            if (file.isFile) file.readText() else ""
        }.getOrDefault("")
        @JavascriptInterface
        fun saveNote(key: String, value: String): Boolean = runCatching {
            require(value.length <= 100000)
            val file = noteFile(key)
            file.parentFile?.mkdirs()
            val atomic = AtomicFile(file)
            val out = atomic.startWrite()
            try { out.write(value.toByteArray(Charsets.UTF_8)); atomic.finishWrite(out) }
            catch (e: Exception) { atomic.failWrite(out); throw e }
        }.isSuccess

        @JavascriptInterface
        fun download(name: String, content: String): Boolean {
            val ok = runCatching { saveToDownloads(name, content) }.isSuccess
            android.util.Log.i("ChessReview", "bridge download name=$name ok=$ok len=${content.length}")
            runOnUiThread {
                Toast.makeText(
                    this@ReviewActivity,
                    getString(if (ok) R.string.saved_to_downloads else R.string.save_failed, name),
                    Toast.LENGTH_SHORT,
                ).show()
            }
            return ok
        }

        @JavascriptInterface
        fun recordPractice(stem: String, completed: Int, total: Int) {
            if (stem.isBlank() || stem.length > 160) return
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching {
                    com.mission9lab.chessreview.progress.ProgressStore.markPractice(
                        this@ReviewActivity,
                        stem,
                        completed,
                        total,
                    )
                }
            }
        }

        @JavascriptInterface
        fun haptic(kind: String) {
            runOnUiThread {
                if (!::webView.isInitialized) return@runOnUiThread
                val code = if (kind == "success") {
                    if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
                } else {
                    HapticFeedbackConstants.CLOCK_TICK
                }
                webView.performHapticFeedback(code)
            }
        }

        @JavascriptInterface
        fun checkPracticeMoveAsync(
            requestId: Int,
            rootFen: String,
            bestUci: String,
            triedUci: String,
            afterFen: String,
            langTag: String,
        ) {
            if (ReviewTasks.state.value?.busy == true) return
            lifecycleScope.launch {
                val outcome = withContext(Dispatchers.IO) {
                    practiceEvalMutex.withLock {
                        runCatching {
                            val bin = EnginePack.resolveBinary(this@ReviewActivity)
                            UciEngine(bin).use { engine ->
                                engine.configure(1, 16)
                                val rootEval = engine.evaluate(rootFen, 350L)
                                val afterEval = engine.evaluate(afterFen, 350L)
                                formatPracticeComparison(triedUci, rootEval, afterEval)
                            }
                        }.getOrNull()
                    }
                } ?: return@launch
                val (isGood, msg) = outcome
                if (::webView.isInitialized) {
                    if (isGood) haptic("success")
                    webView.evaluateJavascript(
                        "window.__onNativeMoveEval && window.__onNativeMoveEval($requestId, $isGood, ${JSONObject.quote(msg)})",
                        null,
                    )
                }
            }
        }
    }

    private fun formatPracticeComparison(
        triedUci: String,
        rootEval: UciEngine.EvalInfo,
        afterEval: UciEngine.EvalInfo,
    ): Pair<Boolean, String> {
        fun rankUserPov(e: UciEngine.EvalInfo, opponentTurn: Boolean): Int {
            if (e.mate != null) {
                if (opponentTurn && e.mate == 0) return 30_000
                val m = if (opponentTurn) -e.mate else e.mate
                return if (m > 0) 30_000 - m * 100 else -30_000 - m * 100
            }
            val cp = e.cp ?: 0
            return if (opponentTurn) -cp else cp
        }
        fun humanUserScore(e: UciEngine.EvalInfo, opponentTurn: Boolean): String {
            if (e.mate != null) {
                if (opponentTurn && e.mate == 0) return "#"
                val m = if (opponentTurn) -e.mate else e.mate
                return (if (m > 0) "+M" else "-M") + kotlin.math.abs(m)
            }
            val cp = (e.cp ?: 0) * (if (opponentTurn) -1 else 1)
            val pawns = cp / 100.0
            return String.format(java.util.Locale.US, "%+.1f", pawns)
        }
        fun arrowUci(uci: String): String =
            if (uci.length >= 4) "${uci.substring(0, 2)}→${uci.substring(2, 4)}" else uci

        val bestRank = rankUserPov(rootEval, opponentTurn = false)
        val triedRank = rankUserPov(afterEval, opponentTurn = true)
        val lossCp = (bestRank - triedRank).coerceAtLeast(0)
        val moveText = arrowUci(triedUci)
        val isGood = lossCp <= 35 || (triedRank >= 450 && bestRank >= 450)
        return if (isGood) {
            true to getString(R.string.live_eval_good, moveText, humanUserScore(afterEval, opponentTurn = true))
        } else {
            val lossPawns = String.format(java.util.Locale.US, "%.1f", (lossCp.coerceAtMost(1500)) / 100.0)
            val reply = afterEval.pvUci.firstOrNull()?.let { getString(R.string.live_eval_reply_fmt, arrowUci(it)) }.orEmpty()
            false to getString(R.string.live_eval_suboptimal, moveText, lossPawns, reply)
        }
    }

    private fun saveToDownloads(name: String, content: String) {
        require(name.isNotBlank() && content.length <= 16 * 1024 * 1024)
        val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120)
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safe)
                put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ChessReview")
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("MediaStore insert failed")
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    ?: throw IOException("MediaStore stream failed")
            } catch (e: Exception) { contentResolver.delete(uri, null, null); throw e }
        } else {
            val dir = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "ChessReview")
            dir.mkdirs()
            File(dir, safe).writeBytes(bytes)
        }
    }

    private fun serve(file: File): WebResourceResponse? {
        if (file.name == "progress.html") {
            runCatching { com.mission9lab.chessreview.progress.ProgressStore.ensureSummaryHtml(this) }
        }
        if (!file.isFile) return null
        val mime = when (file.extension.lowercase()) {
            "html" -> "text/html"
            "pgn" -> "application/x-chess-pgn"
            "txt" -> "text/plain"
            "js" -> "text/javascript"
            "css" -> "text/css"
            "png" -> "image/png"
            "svg" -> "image/svg+xml"
            else -> "application/octet-stream"
        }
        return WebResourceResponse(mime, "utf-8", file.inputStream()).apply {
            // The index.html is rebuilt after every review; never let WebView serve a stale copy.
            responseHeaders = mapOf("Cache-Control" to "no-store")
        }
    }

    /**
     * Blob/clipboard export buttons inside WebView degrade in-app; sharing the actual HTML file
     * gives a fully functional copy in any real browser. Tapping an .ai.txt audit log opens an
     * in-app viewer instead, so the AI's reasoning can be reviewed for wrong analysis.
     */
    private fun currentGameStem(): String? {
        if (!::webView.isInitialized) return null
        val rawUrl = webView.url ?: return null
        val uri = runCatching { android.net.Uri.parse(rawUrl) }.getOrNull() ?: return null
        val lastSeg = uri.lastPathSegment
        if (lastSeg != null && lastSeg.endsWith(".html") && lastSeg != "index.html" && lastSeg != "progress.html") {
            return lastSeg.removeSuffix(".html")
        }
        val frag = uri.fragment.orEmpty()
        if (frag.startsWith("game=")) {
            return android.net.Uri.decode(frag.removePrefix("game=")).takeIf { it.isNotBlank() }
        }
        return null
    }

    private fun deleteCurrentReview() {
        if (ReviewTasks.state.value?.busy == true) {
            Toast.makeText(this, R.string.pause_before_settings, Toast.LENGTH_SHORT).show()
            return
        }
        val stem = currentGameStem() ?: return
        AlertDialog.Builder(this)
            .setTitle(R.string.delete_review)
            .setMessage(getString(R.string.delete_review_confirm, stem))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                lifecycleScope.launch {
                    val remaining = withContext(Dispatchers.IO) {
                        runCatching {
                            val dir = File(filesDir, "chess-reviews").canonicalFile
                            for (suffix in listOf(".html", ".pgn", ".ai.txt")) {
                                val target = File(dir, stem + suffix).canonicalFile
                                if (target.parentFile == dir && target.isFile) {
                                    target.delete()
                                }
                            }
                            val datedRx = Regex("""^\d{4}-\d{2}-\d{2}_.+\.html$""")
                            val rest = dir.listFiles()?.count { it.isFile && datedRx.matches(it.name) } ?: 0
                            if (rest > 0) {
                                if (!com.chaquo.python.Python.isStarted()) {
                                    com.chaquo.python.Python.start(com.chaquo.python.android.AndroidPlatform(applicationContext))
                                }
                                val tplDir = File(filesDir, "templates").apply { mkdirs() }
                                val libTpl = File(tplDir, "library-template.html")
                                assets.open("library-template.html").use { s -> libTpl.outputStream().use { d -> s.copyTo(d) } }
                                com.mission9lab.chessreview.py.PythonBridge.buildLibrary(
                                    dir.absolutePath,
                                    libTpl.absolutePath,
                                    Prefs.resolveLanguage(this@ReviewActivity),
                                )
                                com.mission9lab.chessreview.progress.ProgressStore.ensureSummaryHtml(this@ReviewActivity)
                            } else {
                                File(dir, "index.html").delete()
                                File(dir, "progress.html").delete()
                            }
                            rest
                        }.getOrNull()
                    }
                    if (remaining == null) {
                        Toast.makeText(this@ReviewActivity, R.string.data_failure, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this@ReviewActivity, R.string.review_deleted, Toast.LENGTH_SHORT).show()
                        if (remaining > 0) {
                            webView.clearHistory()
                            webView.loadUrl("https://appassets.androidplatform.net/chess-reviews/index.html")
                        } else {
                            finish()
                        }
                    }
                }
            }
            .show()
    }

    private fun shareCurrentScreenCard() {
        if (!::webView.isInitialized || webView.width <= 0 || webView.height <= 0) return
        runCatching {
            val density = resources.displayMetrics.density
            val footerH = (44 * density).toInt()
            val w = webView.width
            val h = webView.height
            val bmp = Bitmap.createBitmap(w, h + footerH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.parseColor("#F5F4EF"))
            webView.draw(canvas)

            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#235C45") }
            canvas.drawRect(0f, h.toFloat(), w.toFloat(), (h + footerH).toFloat(), barPaint)
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 13f * density
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val titleText = (webView.title?.takeIf { it.isNotBlank() && !it.startsWith("https://") }
                ?: getString(R.string.app_name))
            val padX = 16f * density
            val baseline = h + footerH / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(titleText.take(64), padX, baseline, textPaint)

            val outDir = File(cacheDir, "share-cards").apply { mkdirs() }
            val outFile = File(outDir, "chess-review-card.png")
            outFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()

            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", outFile)
            val intent = Intent(Intent.ACTION_SEND)
                .setType("image/png")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(intent, getString(R.string.share)))
        }.onFailure {
            Toast.makeText(this, getString(R.string.save_failed, "PNG"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareReview() {
        val dir = File(filesDir, "chess-reviews")
        val currentStem = currentGameStem()
        val files = dir.listFiles { f -> f.isFile && f.extension in listOf("html", "txt", "pgn") }
            ?.sortedWith(
                compareByDescending<File> { currentStem != null && (it.nameWithoutExtension == currentStem || it.name.startsWith("$currentStem.")) }
                    .thenByDescending { it.name },
            ).orEmpty()
        val labels = (listOf(getString(R.string.share_image_card)) + files.map { it.name }).toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.share_dialog_title))
            .setItems(labels) { _, which ->
                if (which == 0) {
                    shareCurrentScreenCard()
                    return@setItems
                }
                val file = files[which - 1]
                when {
                    file.extension == "txt" -> showAiLog(file)
                    file.extension == "pgn" -> shareFiles(listOf(file))
                    else -> {
                        // Offer the full package: interactive HTML plus the ready-to-use PGN.
                        val pgn = File(file.parentFile, file.nameWithoutExtension + ".pgn")
                        if (pgn.isFile) {
                            AlertDialog.Builder(this)
                                .setTitle(getString(R.string.share_with, file.name))
                                .setItems(
                                    arrayOf(
                                        getString(R.string.share_html_and_pgn),
                                        getString(R.string.share_html_only),
                                    )
                                ) { _, choice ->
                                    shareFiles(if (choice == 0) listOf(file, pgn) else listOf(file))
                                }
                                .show()
                        } else {
                            shareFiles(listOf(file))
                        }
                    }
                }
            }
            .show()
    }

    private fun shareFiles(files: List<File>) {
        val uris = files.map { FileProvider.getUriForFile(this, "$packageName.fileprovider", it) }
        val intent = if (files.size == 1) {
            Intent(Intent.ACTION_SEND)
                .setType(if (files[0].extension == "pgn") "application/x-chess-pgn" else "text/html")
                .putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE)
                .setType("*/*")
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(intent, getString(R.string.share_with, files.joinToString(" + ") { it.name })))
    }

    private fun showAiLog(file: File) {
        val text = runCatching {
            val raw = file.readText(Charsets.UTF_8)
            if (raw.length > 200_000) raw.take(200_000) + "\n…" else raw
        }.getOrDefault("")
        val view = android.widget.ScrollView(this)
        val tv = android.widget.TextView(this)
        tv.typeface = android.graphics.Typeface.MONOSPACE
        tv.setTextSize(11f)
        tv.setTextIsSelectable(true)
        tv.text = text
        view.addView(tv)
        val pad = (resources.displayMetrics.density * 16).toInt()
        view.setPadding(pad, pad, pad, pad)
        val logTitle = if (BuildConfig.LLM_COACH_ENABLED) R.string.ai_log_title else R.string.ai_log_title_local
        AlertDialog.Builder(this)
            .setTitle(getString(logTitle, file.name))
            .setView(view)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.share) { _, _ ->
                val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
                val intent = Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(intent, getString(R.string.share_with, file.name)))
            }
            .show()
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.apply { stopLoading(); removeJavascriptInterface("ChessApp"); destroy() }
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_GAME_HTML = "game_html"
    }
}
