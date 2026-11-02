package com.mission9lab.chessreview

import android.os.Build
import android.os.Bundle
import android.webkit.WebStorage
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.mission9lab.chessreview.tasks.ReviewTasks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** User-selected local exports only: no automatic upload and no settings/credentials in exports. */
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
                    for (folder in listOf("chess-reviews", "notes")) {
                        File(filesDir, folder).listFiles()?.filter { it.isFile && it.extension in listOf("html", "pgn", "txt") }?.forEach { file ->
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ReviewTasks.state.value?.busy == true) { finish(); return }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad * 2, pad, pad)
        }
        setContentView(ScrollView(this).apply { addView(box) })
        box.addView(TextView(this).apply { text = getString(R.string.data_title); textSize = 22f })
        val local = !BuildConfig.LLM_COACH_ENABLED
        fun str(full: Int, cn: Int): Int = if (local) cn else full
        box.addView(TextView(this).apply { text = getString(str(R.string.data_body, R.string.data_body_local)); textSize = 15f })
        fun button(label: Int, action: () -> Unit) {
            box.addView(MaterialButton(this).apply { setText(label); setOnClickListener { action() } })
        }
        button(str(R.string.export_diagnostics, R.string.export_diagnostics_local)) { diagnostic.launch("chess-review-diagnostics.txt") }
        button(R.string.export_archive) { archive.launch("chess-review-backup.zip") }
        button(R.string.erase_local_reviews) {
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
        // Cloud-key and cloud-consent controls are meaningless in the cn pure-tool build.
        if (BuildConfig.LLM_COACH_ENABLED) {
            button(R.string.remove_api_key) {
                AlertDialog.Builder(this).setMessage(R.string.remove_key_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { _, _ -> Prefs.apiKey = ""; report(true) }.show()
            }
            button(R.string.revoke_cloud) {
                Prefs.privacyAck = false
                Prefs.forceFallbackCoach = true
                report(true)
            }
        }
        button(R.string.back) { finish() }
    }

    private fun report(ok: Boolean) { Toast.makeText(this, if (ok) R.string.data_success else R.string.data_failure, Toast.LENGTH_LONG).show() }
}
