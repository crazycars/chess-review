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
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.appcompat.app.AlertDialog
import com.mission9lab.chessreview.tasks.ReviewTask
import com.mission9lab.chessreview.tasks.ReviewTasks
import com.mission9lab.chessreview.tasks.ReviewService
import androidx.webkit.WebViewCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.mission9lab.chessreview.importing.PlatformImport
import com.mission9lab.chessreview.pipeline.Pipeline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.charset.Charset

class MainActivity : AppCompatActivity() {

    private lateinit var pgnInput: TextInputEditText
    private lateinit var colorGroup: MaterialButtonToggleGroup
    private lateinit var status: TextView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var gameInfo: TextView
    private lateinit var gameInfoCard: MaterialCardView
    private lateinit var btnStart: MaterialButton
    private lateinit var thinkCard: MaterialCardView
    private lateinit var thinkLog: TextView
    private lateinit var thinkScroll: ScrollView

    private var panelHasContent = false
    private var lastThinkKind: Pipeline.ThinkKind? = null
    private var proseExtractor = JsonProseExtractor()
    private var suppressPgnWatcher = false
    private lateinit var btnToLatest: MaterialButton
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val pickPgn = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            loadPgnFromContentUri(uri)
        }
    }

    private fun loadPgnFromContentUri(uri: Uri) {
        runCatching {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val maxFileChars = 4 * 1024 * 1024
            contentResolver.openInputStream(uri)?.bufferedReader()?.use {
                val chars = CharArray(maxFileChars + 1)
                var count = 0
                while (count < chars.size) {
                    val n = it.read(chars, count, chars.size - count)
                    if (n < 0) break
                    count += n
                }
                require(count <= maxFileChars) { getString(R.string.pgn_limit) }
                String(chars, 0, count)
            } ?: error(getString(R.string.task_failed))
        }.onSuccess { text ->
            loadSingleOrMultiPgn(text)
        }.onFailure {
            Toast.makeText(this, getString(R.string.toast_read_fail, it.message), Toast.LENGTH_LONG).show()
        }
    }

    private val onboardingLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == RESULT_OK &&
            result.data?.getBooleanExtra(OnboardingActivity.EXTRA_LOAD_SAMPLE, false) == true
        ) {
            loadSamplePgn()
        }
    }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val pgn = result.data?.getStringExtra(ImportActivity.EXTRA_PGN) ?: return@registerForActivityResult
        val importedColor = result.data?.getStringExtra(ImportActivity.EXTRA_USER_COLOR).orEmpty()
        val picked = applyLoadedPgn(pgn, preferredColor = importedColor, showAutoToast = false)
        val msg = if (picked != null) {
            val sideName = getString(if (picked == "white") R.string.color_white else R.string.color_black)
            getString(R.string.toast_shared) + " · " + getString(R.string.auto_color_fmt, sideName)
        } else {
            getString(R.string.toast_shared)
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Prefs.init(this)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        applySystemBarInsets(findViewById(R.id.root), toolbar)
        if (!BuildConfig.LLM_COACH_ENABLED) {
            // Pure-tool build: neutral "process" wording instead of the AI-streaming label.
            // The hint must be set here too: the layout's static android:text would otherwise
            // show the AI-streaming copy until the first task render runs clearThinkPanel().
            findViewById<TextView>(R.id.ai_process_title_tv).setText(R.string.ai_process_title_local)
            findViewById<TextView>(R.id.think_log).setText(R.string.ai_process_hint_local)
        }
        tintToolbarMenu(toolbar)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_library -> {
                    startActivity(Intent(this, ReviewActivity::class.java))
                    true
                }
                R.id.action_settings -> {
                    if (ReviewTasks.state.value?.busy == true) {
                        Toast.makeText(this, R.string.pause_before_settings, Toast.LENGTH_SHORT).show()
                        return@setOnMenuItemClickListener true
                    }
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
        thinkCard = findViewById(R.id.think_card)
        thinkLog = findViewById(R.id.think_log)
        thinkScroll = findViewById(R.id.think_scroll)
        btnToLatest = findViewById(R.id.btn_to_latest)
        btnToLatest.setOnClickListener {
            thinkScroll.post { thinkScroll.fullScroll(View.FOCUS_DOWN) }
            btnToLatest.visibility = View.GONE
        }
        thinkScroll.setOnScrollChangeListener { _, _, _, _, _ -> updateToLatestButton() }

        pgnInput.doAfterTextChanged { editable ->
            if (!suppressPgnWatcher && ReviewTasks.state.value?.busy != true) {
                val text = editable?.toString().orEmpty()
                showHeaderPreview(text)
                detectSavedUserColor(text)?.let { side ->
                    colorGroup.check(if (side == "white") R.id.color_white else R.id.color_black)
                }
            }
        }

        findViewById<MaterialButton>(R.id.btn_paste).setOnClickListener { pasteFromClipboard() }
        findViewById<MaterialButton>(R.id.btn_pick_file).setOnClickListener {
            pickPgn.launch(arrayOf("application/x-chess-pgn", "application/octet-stream", "text/*", "*/*"))
        }
        findViewById<MaterialButton>(R.id.btn_sample).setOnClickListener { loadSamplePgn() }
        findViewById<MaterialButton>(R.id.btn_import).setOnClickListener {
            importLauncher.launch(Intent(this, ImportActivity::class.java))
        }
        btnStart.setOnClickListener { startReview() }
        findViewById<MaterialButton>(R.id.btn_pause).setOnClickListener { ReviewService.pause(this) }
        findViewById<MaterialButton>(R.id.btn_resume).setOnClickListener {
            val task = ReviewTasks.state.value ?: return@setOnClickListener
            if (!Prefs.privacyAck && !Prefs.forceFallbackCoach) { Prefs.forceFallbackCoach = true }
            if (task.resumable) { clearThinkPanel(); ReviewService.start(this, task) }
        }
        findViewById<MaterialButton>(R.id.btn_result).setOnClickListener {
            openReviewScreen(ReviewTasks.state.value?.result)
        }
        if (savedInstanceState == null) ReviewTasks.state.value?.takeIf { it.busy || it.resumable }?.let {
            suppressPgnWatcher = true
            try {
                pgnInput.setText(it.pgn)
            } finally {
                suppressPgnWatcher = false
            }
            colorGroup.check(if (it.color == "white") R.id.color_white else R.id.color_black)
            showHeaderPreview(it.pgn)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch { ReviewTasks.state.collect { renderTask(it) } }
                launch { ReviewTasks.events.collect { (kind, text) -> appendThink(kind, text) } }
            }
        }

        handleSharedText(intent)
        checkWebViewVersion()
        maybeShowOnboarding()
    }

    private fun openReviewScreen(gameHtml: String? = null) {
        val intent = Intent(this, ReviewActivity::class.java)
        if (!gameHtml.isNullOrBlank()) {
            intent.putExtra(ReviewActivity.EXTRA_GAME_HTML, gameHtml)
        }
        startActivity(intent)
    }

    private fun maybeShowOnboarding() {
        if (!Prefs.privacyAck && !Prefs.forceFallbackCoach) {
            Prefs.forceFallbackCoach = true
        }
        if (!Prefs.onboardingDone) {
            onboardingLauncher.launch(Intent(this, OnboardingActivity::class.java))
        }
    }

    private fun loadSamplePgn() {
        runCatching {
            assets.open("sample.pgn").bufferedReader(Charset.forName("UTF-8")).use { it.readText() }
        }.onSuccess { text ->
            suppressPgnWatcher = true
            try {
                pgnInput.setText(text)
            } finally {
                suppressPgnWatcher = false
            }
            showHeaderPreview(text)
            colorGroup.check(R.id.color_white)
            Toast.makeText(this, getString(R.string.toast_sample_loaded), Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, getString(R.string.toast_read_fail, it.message), Toast.LENGTH_LONG).show()
        }
    }

    /** Accept a PGN shared from other apps (ACTION_SEND text/plain), e.g. chess apps or IM. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleSharedText(intent)
    }

    private fun pasteFromClipboard() {
        if (ReviewTasks.state.value?.busy == true) return
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        val clipText = cm?.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        if (clipText.isEmpty()) {
            Toast.makeText(this, R.string.clipboard_empty, Toast.LENGTH_SHORT).show()
            return
        }
        if (PlatformImport.hasSupportedGameUrl(clipText)) {
            fetchPgnFromUrl(clipText)
            return
        }
        loadSingleOrMultiPgn(clipText)
    }

    private fun handleSharedText(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            val viewUri = intent.data
            if (viewUri != null) {
                if (ReviewTasks.state.value?.busy == true) {
                    Toast.makeText(this, R.string.input_unavailable, Toast.LENGTH_LONG).show()
                } else {
                    loadPgnFromContentUri(viewUri)
                }
                return
            }
        }
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT) ?: return
        if (text.isBlank()) return
        if (ReviewTasks.state.value?.busy == true) {
            Toast.makeText(this, R.string.input_unavailable, Toast.LENGTH_LONG).show()
            return
        }
        if (PlatformImport.hasSupportedGameUrl(text)) {
            fetchPgnFromUrl(text)
            return
        }
        if (looksLikePgn(text)) {
            loadSingleOrMultiPgn(text, isShared = true)
        }
    }

    private fun loadSingleOrMultiPgn(text: String, isShared: Boolean = false) {
        val multi = PlatformImport.splitMultiPgn(text)
        if (multi.size > 1) {
            val labels = multi.map { it.label }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.pick_game_from_multi, multi.size))
                .setItems(labels) { _, which ->
                    val chosen = multi[which]
                    applyLoadedPgn(chosen.pgn)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        if (text.length > ReviewTask.MAX_PGN_CHARS) {
            Toast.makeText(this, R.string.pgn_limit, Toast.LENGTH_LONG).show()
            return
        }
        val picked = applyLoadedPgn(text, showAutoToast = !isShared)
        if (isShared) {
            val msg = if (picked != null) {
                val sideName = getString(if (picked == "white") R.string.color_white else R.string.color_black)
                getString(R.string.toast_shared) + " · " + getString(R.string.auto_color_fmt, sideName)
            } else {
                getString(R.string.toast_shared)
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun fetchPgnFromUrl(rawUrlText: String, onLoaded: (() -> Unit)? = null) {
        fun perform() {
            lifecycleScope.launch {
                btnStart.isEnabled = false
                status.text = getString(R.string.fetching_url_pgn)
                progress.isIndeterminate = true
                progress.visibility = View.VISIBLE
                try {
                    val (fetchedPgn, sideHint) = withContext(Dispatchers.IO) {
                        PlatformImport.fetchGameByUrl(rawUrlText, Prefs.chessComUsername)
                    }
                    status.text = ""
                    val picked = applyLoadedPgn(fetchedPgn, preferredColor = sideHint, showAutoToast = false)
                    val msg = if (picked != null) {
                        val sideName = getString(if (picked == "white") R.string.color_white else R.string.color_black)
                        getString(R.string.toast_shared) + " · " + getString(R.string.auto_color_fmt, sideName)
                    } else {
                        getString(R.string.toast_shared)
                    }
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                    onLoaded?.invoke()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    status.text = ""
                    val errText = if (e.message == "chesscom_need_user") {
                        getString(R.string.chesscom_url_need_user)
                    } else {
                        getString(R.string.import_fail, e.message ?: e.javaClass.simpleName)
                    }
                    Toast.makeText(this@MainActivity, errText, Toast.LENGTH_LONG).show()
                } finally {
                    progress.isIndeterminate = false
                    if (ReviewTasks.state.value?.busy != true) {
                        progress.visibility = View.GONE
                        btnStart.isEnabled = true
                    }
                }
            }
        }
        if (!Prefs.privacyAck) {
            AlertDialog.Builder(this)
                .setMessage(R.string.fetch_url_privacy)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ -> perform() }
                .show()
        } else {
            perform()
        }
    }

    private fun applyLoadedPgn(
        text: String,
        preferredColor: String? = null,
        showAutoToast: Boolean = true,
    ): String? {
        suppressPgnWatcher = true
        try {
            pgnInput.setText(text)
        } finally {
            suppressPgnWatcher = false
        }
        showHeaderPreview(text)
        val side = preferredColor?.takeIf { it == "white" || it == "black" } ?: detectSavedUserColor(text)
        if (side != null) {
            colorGroup.check(if (side == "white") R.id.color_white else R.id.color_black)
            if (showAutoToast) {
                val sideName = getString(if (side == "white") R.string.color_white else R.string.color_black)
                Toast.makeText(this, getString(R.string.auto_color_fmt, sideName), Toast.LENGTH_SHORT).show()
            }
        }
        return side
    }

    private fun detectSavedUserColor(text: String): String? {
        val white = Regex("""\[White\s+"([^"]*)"""").find(text)?.groupValues?.get(1)?.trim().orEmpty()
        val black = Regex("""\[Black\s+"([^"]*)"""").find(text)?.groupValues?.get(1)?.trim().orEmpty()
        if (white.isEmpty() && black.isEmpty()) return null
        val knownUsers = listOf(Prefs.lichessUsername.trim().trimStart('@'), Prefs.chessComUsername.trim())
            .filter { it.isNotEmpty() }
        if (knownUsers.isEmpty()) return null
        val matchW = knownUsers.any { white.equals(it, ignoreCase = true) }
        val matchB = knownUsers.any { black.equals(it, ignoreCase = true) }
        return when {
            matchW && !matchB -> "white"
            matchB && !matchW -> "black"
            else -> null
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
        val result = Regex("""\[Result\s+"([^"]*)"""").find(text)?.groupValues?.get(1)
            ?.takeIf { it != "*" && it.isNotBlank() }
        if (white != null || black != null) {
            gameInfoCard.visibility = View.VISIBLE
            val suffix = buildString {
                if (!date.isNullOrBlank()) append(" · ").append(date)
                if (!result.isNullOrBlank()) append(" · ").append(result)
            }
            gameInfo.text = getString(
                R.string.white_black_fmt,
                white ?: "?",
                black ?: "?",
                suffix,
            )
        } else {
            gameInfoCard.visibility = View.GONE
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
        if (PlatformImport.hasSupportedGameUrl(pgn)) {
            fetchPgnFromUrl(pgn)
            return
        }
        val multi = PlatformImport.splitMultiPgn(pgn)
        if (multi.size > 1) {
            loadSingleOrMultiPgn(pgn)
            return
        }
        val userColor = when (colorGroup.checkedButtonId) {
            R.id.color_white -> "white"
            R.id.color_black -> "black"
            else -> {
                val detected = detectSavedUserColor(pgn)
                if (detected != null) {
                    colorGroup.check(if (detected == "white") R.id.color_white else R.id.color_black)
                    detected
                } else {
                    Toast.makeText(this, getString(R.string.toast_pick_color), Toast.LENGTH_SHORT).show()
                    return
                }
            }
        }
        if (!Prefs.privacyAck && !Prefs.forceFallbackCoach) {
            Prefs.forceFallbackCoach = true
        }
        if (!Prefs.canStartReview()) {
            Toast.makeText(this, getString(R.string.onboarding_need_privacy), Toast.LENGTH_LONG).show()
            return
        }

        if (ReviewTasks.state.value?.busy == true) return
        if (pgn.length > ReviewTask.MAX_PGN_CHARS) {
            Toast.makeText(this, R.string.pgn_limit, Toast.LENGTH_LONG).show(); return
        }
        fun launchTask() {
            clearThinkPanel()
            val task = ReviewTasks.create(pgn, userColor)
            ReviewService.start(this, task)
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (ReviewTasks.state.value?.resumable == true) {
            AlertDialog.Builder(this).setMessage(R.string.replace_task)
                .setPositiveButton(R.string.start_review) { _, _ -> launchTask() }
                .setNegativeButton(android.R.string.cancel, null).show()
        } else launchTask()
    }

    private fun renderTask(task: ReviewTask?) {
        val busy = task?.busy == true
        setBusy(busy)
        findViewById<MaterialButton>(R.id.btn_pause).visibility = if (busy) View.VISIBLE else View.GONE
        findViewById<MaterialButton>(R.id.btn_resume).visibility = if (task?.resumable == true) View.VISIBLE else View.GONE
        val btnResult = findViewById<MaterialButton>(R.id.btn_result)
        btnResult.visibility = if (task?.status == "succeeded") View.VISIBLE else View.GONE
        btnResult.setText(if (!task?.result.isNullOrBlank()) R.string.open_latest_review else R.string.open_library)
        if (task == null) {
            status.text = ""
            progress.visibility = View.GONE
            clearThinkPanel()
            return
        }
        thinkCard.visibility = if (busy || panelHasContent) View.VISIBLE else View.GONE
        // Pure-tool build picks wording without AI/API mentions for user-visible statuses.
        fun str(full: Int, local: Int) = getString(if (BuildConfig.LLM_COACH_ENABLED) full else local)
        status.text = when (task.status) {
            "paused" -> str(
                if (task.error == "timeout") R.string.task_timeout else R.string.task_paused,
                if (task.error == "timeout") R.string.task_timeout_local else R.string.task_paused_local,
            )
            "failed" -> str(
                if (task.error == "storage_error") R.string.task_storage_error else R.string.task_failed,
                if (task.error == "storage_error") R.string.task_storage_error else R.string.task_failed_local,
            )
            "succeeded" -> str(
                if (task.engineOnly) R.string.task_engine_only else R.string.task_complete,
                R.string.task_engine_only_local,
            )
            else -> task.step.ifBlank { getString(R.string.review_background) }
        }
        if (busy && task.total > 0) {
            progress.visibility = View.VISIBLE
            progress.max = task.total
            progress.setProgressCompat(task.done, true)
        }
        if (task.status == "succeeded" && !task.opened) {
            ReviewTasks.update(true) { it.copy(opened = true) }
            openReviewScreen(task.result)
        }
    }

    private fun clearThinkPanel() {
        val hint = if (BuildConfig.LLM_COACH_ENABLED) R.string.ai_process_hint else R.string.ai_process_hint_local
        thinkLog.setText(getString(hint), TextView.BufferType.EDITABLE)
        panelHasContent = false
        lastThinkKind = null
        proseExtractor = JsonProseExtractor()
        btnToLatest.visibility = View.GONE
        thinkCard.visibility = View.GONE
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
        thinkCard.visibility = View.VISIBLE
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
        pgnInput.isEnabled = !busy
        for (id in listOf(R.id.btn_paste, R.id.btn_pick_file, R.id.btn_sample, R.id.btn_import, R.id.color_white, R.id.color_black)) {
            findViewById<View>(id).isEnabled = !busy
        }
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
