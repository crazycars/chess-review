package com.mission9lab.chessreview

import android.content.ContentValues
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.webkit.WebViewAssetLoader
import com.google.android.material.appbar.MaterialToolbar
import java.io.File
import java.io.IOException

/**
 * Renders the generated library/review HTML from filesDir/chess-reviews through
 * WebViewAssetLoader (https://appassets.androidplatform.net). loadDataWithBaseURL is not used:
 * library HTML embeds every review and easily exceeds WebView data-URL limits.
 */
class ReviewActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_review)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        applySystemBarInsets(findViewById(R.id.root), toolbar)
        val color = ContextCompat.getColor(this, R.color.md_theme_on_primary)
        for (i in 0 until toolbar.menu.size()) {
            toolbar.menu.getItem(i).icon?.mutate()?.setTint(color)
        }
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_share) {
                shareReview()
                true
            } else {
                false
            }
        }

        webView = findViewById(R.id.webview)

        val reviewsDir = File(filesDir, "chess-reviews")
        val index = File(reviewsDir, "index.html")
        if (!index.isFile) {
            Toast.makeText(this, getString(R.string.no_reviews_yet), Toast.LENGTH_SHORT).show()
            finish()
            return
        }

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
            override fun onPageFinished(view: WebView, url: String) {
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
        webView.loadUrl("https://appassets.androidplatform.net/chess-reviews/index.html")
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

    private fun serve(file: File): WebResourceResponse? {        if (!file.isFile) return null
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
    private fun shareReview() {
        val dir = File(filesDir, "chess-reviews")
        val files = dir.listFiles { f -> f.isFile && f.extension in listOf("html", "txt", "pgn") }
            ?.sortedByDescending { it.name } ?: return
        if (files.isEmpty()) return
        val names = files.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.share_dialog_title))
            .setItems(names) { _, which ->
                val file = files[which]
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
}
