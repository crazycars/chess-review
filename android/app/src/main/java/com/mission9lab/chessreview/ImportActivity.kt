package com.mission9lab.chessreview

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.mission9lab.chessreview.importing.ImportedGame
import com.mission9lab.chessreview.importing.PlatformImport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ImportActivity : AppCompatActivity() {
    private val games = ArrayList<ImportedGame>()
    private lateinit var adapter: ArrayAdapter<String>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_import)
        Prefs.init(this)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        applySystemBarInsets(findViewById(R.id.root), toolbar)
        toolbar.setNavigationOnClickListener { finish() }

        val lichessUser = findViewById<TextInputEditText>(R.id.lichess_user)
        val chessUser = findViewById<TextInputEditText>(R.id.chesscom_user)
        lichessUser.setText(Prefs.lichessUsername)
        chessUser.setText(Prefs.chessComUsername)

        val list = findViewById<ListView>(R.id.game_list)
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, ArrayList())
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            val game = games.getOrNull(position) ?: return@setOnItemClickListener
            setResult(
                Activity.RESULT_OK,
                Intent().putExtra(EXTRA_PGN, game.pgn).putExtra(EXTRA_SOURCE, game.source),
            )
            finish()
        }

        findViewById<MaterialButton>(R.id.btn_lichess).setOnClickListener {
            val user = lichessUser.text?.toString()?.trim().orEmpty()
            Prefs.lichessUsername = user
            fetch { PlatformImport.fetchLichessRecent(user) }
        }
        findViewById<MaterialButton>(R.id.btn_chesscom).setOnClickListener {
            val user = chessUser.text?.toString()?.trim().orEmpty()
            Prefs.chessComUsername = user
            fetch { PlatformImport.fetchChessComRecent(user) }
        }
    }

    private fun fetch(block: () -> List<ImportedGame>) {
        if (!Prefs.privacyAck) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setMessage(R.string.import_privacy)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ -> performFetch(block) }.show()
            return
        }
        performFetch(block)
    }

    private fun performFetch(block: () -> List<ImportedGame>) {
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { block() }
                games.clear()
                games.addAll(result)
                adapter.clear()
                if (result.isEmpty()) {
                    Toast.makeText(this@ImportActivity, getString(R.string.import_empty), Toast.LENGTH_SHORT).show()
                } else {
                    adapter.addAll(
                        result.map {
                            "${it.white} vs ${it.black} · ${it.source} · ${it.playedAt.take(10)}"
                        },
                    )
                }
                adapter.notifyDataSetChanged()
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                Toast.makeText(
                    this@ImportActivity,
                    getString(R.string.import_fail, e.message ?: e.javaClass.simpleName),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    companion object {
        const val EXTRA_PGN = "pgn"
        const val EXTRA_SOURCE = "source"
    }
}
