package com.mission9lab.chessreview

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.mission9lab.chessreview.importing.ImportedGame
import com.mission9lab.chessreview.importing.PlatformImport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ImportActivity : AppCompatActivity() {
    private val games = ArrayList<ImportedGame>()
    private lateinit var adapter: ArrayAdapter<ImportedGame>
    private lateinit var btnLichess: MaterialButton
    private lateinit var btnChessCom: MaterialButton
    private lateinit var progress: LinearProgressIndicator
    private lateinit var statusTv: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_import)
        Prefs.init(this)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        applySystemBarInsets(findViewById(R.id.root), toolbar)
        toolbar.setNavigationOnClickListener { finish() }

        val lichessUser = findViewById<TextInputEditText>(R.id.lichess_user)
        val chessUser = findViewById<TextInputEditText>(R.id.chesscom_user)
        btnLichess = findViewById(R.id.btn_lichess)
        btnChessCom = findViewById(R.id.btn_chesscom)
        progress = findViewById(R.id.import_progress)
        statusTv = findViewById(R.id.import_status)

        lichessUser.setText(Prefs.lichessUsername)
        chessUser.setText(Prefs.chessComUsername)

        val list = findViewById<ListView>(R.id.game_list)
        adapter = object : ArrayAdapter<ImportedGame>(this, android.R.layout.simple_list_item_2, android.R.id.text1, games) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                val item = getItem(position) ?: return view
                val title = view.findViewById<TextView>(android.R.id.text1)
                val sub = view.findViewById<TextView>(android.R.id.text2)

                val sb = SpannableStringBuilder()
                val outcomeLabel = when (item.userOutcome) {
                    "win" -> getString(R.string.import_win)
                    "loss" -> getString(R.string.import_loss)
                    "draw" -> getString(R.string.import_draw)
                    else -> ""
                }
                if (outcomeLabel.isNotEmpty()) {
                    val badge = "[$outcomeLabel] "
                    val badgeColor = when (item.userOutcome) {
                        "win" -> Color.parseColor("#235C45")
                        "loss" -> Color.parseColor("#A64435")
                        else -> MaterialColors.getColor(view, com.google.android.material.R.attr.colorOnSurfaceVariant)
                    }
                    sb.append(badge)
                    sb.setSpan(ForegroundColorSpan(badgeColor), 0, badge.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(StyleSpan(Typeface.BOLD), 0, badge.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                sb.append("${item.white} vs ${item.black}")
                title.text = sb
                title.textSize = 15f

                val sideTag = when (item.userSide) {
                    "white" -> getString(R.string.color_white)
                    "black" -> getString(R.string.color_black)
                    else -> ""
                }
                val metaParts = listOf(item.playedAt, item.source, item.speed, sideTag, item.result)
                    .filter { it.isNotBlank() }
                sub.text = metaParts.joinToString(" · ")
                sub.textSize = 12.5f
                sub.setTextColor(MaterialColors.getColor(view, com.google.android.material.R.attr.colorOnSurfaceVariant))
                return view
            }
        }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            val game = games.getOrNull(position) ?: return@setOnItemClickListener
            setResult(
                Activity.RESULT_OK,
                Intent()
                    .putExtra(EXTRA_PGN, game.pgn)
                    .putExtra(EXTRA_SOURCE, game.source)
                    .putExtra(EXTRA_USER_COLOR, game.userSide),
            )
            finish()
        }

        btnLichess.setOnClickListener {
            val user = lichessUser.text?.toString()?.trim().orEmpty()
            Prefs.lichessUsername = user
            fetch { PlatformImport.fetchLichessRecent(user) }
        }
        btnChessCom.setOnClickListener {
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

    private fun setFetching(loading: Boolean) {
        btnLichess.isEnabled = !loading
        btnChessCom.isEnabled = !loading
        progress.visibility = if (loading) View.VISIBLE else View.GONE
        statusTv.text = getString(if (loading) R.string.import_fetching else R.string.import_pick)
    }

    private fun performFetch(block: () -> List<ImportedGame>) {
        lifecycleScope.launch {
            setFetching(true)
            try {
                val result = withContext(Dispatchers.IO) { block() }
                games.clear()
                games.addAll(result)
                if (result.isEmpty()) {
                    Toast.makeText(this@ImportActivity, getString(R.string.import_empty), Toast.LENGTH_SHORT).show()
                }
                adapter.notifyDataSetChanged()
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                Toast.makeText(
                    this@ImportActivity,
                    getString(R.string.import_fail, e.message ?: e.javaClass.simpleName),
                    Toast.LENGTH_LONG,
                ).show()
            } finally {
                setFetching(false)
            }
        }
    }

    companion object {
        const val EXTRA_PGN = "pgn"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_USER_COLOR = "user_color"
    }
}
