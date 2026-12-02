package com.mission9lab.chessreview

import android.os.Build
import android.os.Bundle
import android.util.AtomicFile
import android.view.View
import android.webkit.WebStorage
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.mission9lab.chessreview.py.PythonBridge
import com.mission9lab.chessreview.tasks.ReviewTasks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** User-selected local exports & restores only: no automatic upload and no settings/credentials in exports. */
class DataActivity : AppCompatActivity() {

    private val diagnostic = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) lifecycleScope.launch {
            report(runCatching { withContext(Dispatchers.IO) {
                val text = buildString {
                    appendLine("Chess Review ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    appendLine("Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
                    appendLine("ABI ${Build.SUPPORTED_ABIS.joinToString()}")
                    appendLine("No PGN, names, API keys, endpoint, device id or model output included.")
                    for (name in listOf("outcomes.jsonl", "last-crash.txt")) {
                        val file = File(filesDir, "diagnostics/$name")
                        if (file.isFile) { appendLine(name); appendLine(file.readText().take(50000)) }
                    }
                }
                contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use { it.write(text) } ?: error("open_failed")
            } }.isSuccess)
        }
    }

    private val archive = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) lifecycleScope.launch {
            report(runCatching { withContext(Dispatchers.IO) {
                val output = contentResolver.openOutputStream(uri, "wt") ?: error("open_failed")
                ZipOutputStream(output).use { zip ->
                    for (folder in listOf("chess-reviews", "notes", "progress")) {
                        File(filesDir, folder).listFiles()?.filter { it.isFile && it.extension in listOf("html", "pgn", "txt", "jsonl") }?.forEach { file ->
                            zip.putNextEntry(ZipEntry("$folder/${file.name}"))
                            file.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
                        }
                    }
                    zip.putNextEntry(ZipEntry("README.txt"))
                    zip.write("Open chess-reviews/index.html in a browser. Notes saved by this version are under notes/. API keys and settings are excluded. Older notes are copied when the corresponding review is opened.\n".toByteArray())
                    zip.closeEntry()
                }
            } }.isSuccess)
        }
    }

    private val restoreZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val res = runCatching {
                withContext(Dispatchers.IO) {
                    check(ReviewTasks.state.value?.busy != true)
                    val reviewsDir = File(filesDir, "chess-reviews").apply { mkdirs() }
                    val notesDir = File(filesDir, "notes").apply { mkdirs() }
                    val progressDir = File(filesDir, "progress").apply { mkdirs() }
                    val safeReviewName = Regex("""^[\p{L}\p{N}._-]{1,120}\.(html|pgn|txt)$""")
                    val safeNoteName = Regex("""^[0-9a-f]{64}\.txt$""")
                    var restoredReviews = 0
                    var restoredNotes = 0
                    var restoredProgress = false
                    var totalBytes = 0L
                    var entryCount = 0
                    val maxTotalBytes = 128L * 1024L * 1024L
                    val maxSingleBytes = 16 * 1024 * 1024

                    val input = contentResolver.openInputStream(uri) ?: error("open_failed")
                    ZipInputStream(input.buffered()).use { zis ->
                        while (true) {
                            val entry = zis.nextEntry ?: break
                            entryCount++
                            check(entryCount <= 2000) { "too_many_entries" }
                            if (entry.isDirectory) {
                                zis.closeEntry()
                                continue
                            }
                            val norm = entry.name.replace('\\', '/').trimStart('/')
                            if (norm.contains("..")) {
                                zis.closeEntry()
                                continue
                            }
                            val target: File? = when {
                                norm.startsWith("chess-reviews/") -> {
                                    val base = norm.removePrefix("chess-reviews/")
                                    if (!base.contains('/') && base != "index.html" && base != "progress.html" && safeReviewName.matches(base)) {
                                        File(reviewsDir, base)
                                    } else null
                                }
                                norm.startsWith("notes/") -> {
                                    val base = norm.removePrefix("notes/")
                                    if (!base.contains('/') && safeNoteName.matches(base)) {
                                        File(notesDir, base)
                                    } else null
                                }
                                norm == "progress/history.jsonl" -> File(progressDir, "history.jsonl")
                                else -> null
                            }
                            if (target == null) {
                                zis.closeEntry()
                                continue
                            }
                            val maxItem = if (norm.startsWith("notes/")) 100_000 else maxSingleBytes
                            val buf = ByteArrayOutputStream()
                            val chunk = ByteArray(16 * 1024)
                            while (true) {
                                val n = zis.read(chunk)
                                if (n < 0) break
                                totalBytes += n
                                check(totalBytes <= maxTotalBytes && buf.size() + n <= maxItem) { "archive_too_large" }
                                buf.write(chunk, 0, n)
                            }
                            val canonicalParent = when {
                                norm.startsWith("notes/") -> notesDir.canonicalFile
                                norm.startsWith("progress/") -> progressDir.canonicalFile
                                else -> reviewsDir.canonicalFile
                            }
                            check(target.canonicalFile.parentFile == canonicalParent) { "invalid_path" }
                            writeAtomicBytes(target, buf.toByteArray())
                            when {
                                norm.startsWith("notes/") -> restoredNotes++
                                norm.startsWith("progress/") -> restoredProgress = true
                                target.extension.equals("html", ignoreCase = true) -> restoredReviews++
                            }
                            zis.closeEntry()
                        }
                    }

                    if (restoredProgress || restoredReviews > 0) {
                        com.mission9lab.chessreview.progress.ProgressStore.ensureSummaryHtml(this@DataActivity)
                    }

                    if (restoredReviews > 0 || reviewsDir.listFiles()?.any { it.extension == "html" && it.name != "index.html" } == true) {
                        if (!Python.isStarted()) {
                            Python.start(AndroidPlatform(applicationContext))
                        }
                        val tplDir = File(filesDir, "templates").apply { mkdirs() }
                        val libTpl = File(tplDir, "library-template.html")
                        assets.open("library-template.html").use { src ->
                            libTpl.outputStream().use { dst -> src.copyTo(dst) }
                        }
                        PythonBridge.buildLibrary(
                            reviewsDir.absolutePath,
                            libTpl.absolutePath,
                            Prefs.resolveLanguage(this@DataActivity),
                        )
                    }
                    restoredReviews to restoredNotes
                }
            }
            res.onSuccess { (revCount, noteCount) ->
                if (revCount == 0 && noteCount == 0) {
                    Toast.makeText(this@DataActivity, R.string.import_archive_empty, Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(
                        this@DataActivity,
                        getString(R.string.import_archive_done, revCount, noteCount),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }.onFailure {
                report(false)
            }
        }
    }

    private fun writeAtomicBytes(file: File, bytes: ByteArray) {
        val atomic = AtomicFile(file)
        val out = atomic.startWrite()
        try {
            out.write(bytes)
            atomic.finishWrite(out)
        } catch (e: Exception) {
            atomic.failWrite(out)
            throw e
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        if (ReviewTasks.state.value?.busy == true) { finish(); return }
        setContentView(R.layout.activity_data)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        applySystemBarInsets(findViewById(R.id.root), toolbar)
        toolbar.setNavigationOnClickListener { finish() }

        val local = !BuildConfig.LLM_COACH_ENABLED
        fun str(full: Int, cn: Int): Int = if (local) cn else full

        findViewById<TextView>(R.id.data_body_tv).setText(str(R.string.data_body, R.string.data_body_local))
        findViewById<MaterialButton>(R.id.btn_export_diagnostics).apply {
            setText(str(R.string.export_diagnostics, R.string.export_diagnostics_local))
            setOnClickListener { diagnostic.launch("chess-review-diagnostics.txt") }
        }
        findViewById<MaterialButton>(R.id.btn_export_archive).setOnClickListener {
            archive.launch("chess-review-backup.zip")
        }
        findViewById<MaterialButton>(R.id.btn_import_archive).setOnClickListener {
            restoreZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*"))
        }

        val cloudCard = findViewById<MaterialCardView>(R.id.card_data_cloud)
        if (!BuildConfig.LLM_COACH_ENABLED) {
            cloudCard.visibility = View.GONE
        } else {
            findViewById<MaterialButton>(R.id.btn_remove_key).setOnClickListener {
                AlertDialog.Builder(this).setMessage(R.string.remove_key_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { _, _ -> Prefs.apiKey = ""; report(true) }
                    .show()
            }
            findViewById<MaterialButton>(R.id.btn_revoke_cloud).setOnClickListener {
                Prefs.privacyAck = false
                Prefs.forceFallbackCoach = true
                report(true)
            }
        }

        findViewById<MaterialButton>(R.id.btn_erase_reviews).setOnClickListener {
            AlertDialog.Builder(this).setTitle(R.string.erase_local_reviews)
                .setMessage(str(R.string.erase_confirm, R.string.erase_confirm_local))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    lifecycleScope.launch {
                        val ok = withContext(Dispatchers.IO) { runCatching {
                            check(ReviewTasks.state.value?.busy != true)
                            for (name in listOf("chess-reviews", "notes", "work", "diagnostics", "progress")) {
                                val target = File(filesDir, name).canonicalFile
                                check(target.parentFile == filesDir.canonicalFile)
                                check(!target.exists() || target.deleteRecursively())
                            }
                            ReviewTasks.clear()
                        }.isSuccess }
                        if (ok) WebStorage.getInstance().deleteAllData()
                        report(ok)
                    }
                }.show()
        }
    }

    private fun report(ok: Boolean) {
        Toast.makeText(this, if (ok) R.string.data_success else R.string.data_failure, Toast.LENGTH_LONG).show()
    }
}
