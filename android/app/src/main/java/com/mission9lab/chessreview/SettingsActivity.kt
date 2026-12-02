package com.mission9lab.chessreview

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.mission9lab.chessreview.llm.LlmCoach
import com.mission9lab.chessreview.llm.CoachEndpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {

    private data class ProviderPreset(val label: String, val baseUrl: String, val model: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        Prefs.init(this)
        if (com.mission9lab.chessreview.tasks.ReviewTasks.state.value?.busy == true) {
            Toast.makeText(this, R.string.pause_before_settings, Toast.LENGTH_LONG).show()
            finish(); return
        }

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        applySystemBarInsets(findViewById(R.id.root), toolbar)
        toolbar.setNavigationOnClickListener { finish() }

        val baseUrl = findViewById<TextInputEditText>(R.id.base_url)
        val apiKey = findViewById<TextInputEditText>(R.id.api_key)
        val model = findViewById<TextInputEditText>(R.id.model)
        val screenMs = findViewById<TextInputEditText>(R.id.screen_ms)
        val refineMs = findViewById<TextInputEditText>(R.id.refine_ms)
        val deepThink = findViewById<MaterialSwitch>(R.id.deep_think)
        val coachModeGroup = findViewById<MaterialButtonToggleGroup>(R.id.coach_mode_group)
        val localModeHint = findViewById<TextView>(R.id.local_mode_hint)
        val cloudConfigContainer = findViewById<LinearLayout>(R.id.cloud_config_container)
        val providerChips = findViewById<ChipGroup>(R.id.provider_chips)
        val language = findViewById<Spinner>(R.id.language)
        val testResult = findViewById<TextView>(R.id.test_result)

        // cn (domestic-store) build compiles the whole cloud section out of the UI.
        val llmCoach = BuildConfig.LLM_COACH_ENABLED
        if (!llmCoach) {
            toolbar.setTitle(R.string.settings_title_local)
            findViewById<com.google.android.material.card.MaterialCardView>(R.id.card_cloud).visibility =
                View.GONE
            findViewById<MaterialSwitch>(R.id.deep_think).visibility = View.GONE
            findViewById<TextView>(R.id.api_key_note).visibility = View.GONE
            Prefs.forceFallbackCoach = true
        }

        val presets = listOf(
            ProviderPreset("GLM (BigModel)", "https://open.bigmodel.cn/api/paas/v4/", "glm-4.6"),
            ProviderPreset("DeepSeek", "https://api.deepseek.com/v1/", "deepseek-chat"),
            ProviderPreset("OpenAI", "https://api.openai.com/v1/", "gpt-4o-mini"),
            ProviderPreset("Qwen", "https://dashscope.aliyuncs.com/compatible-mode/v1/", "qwen-plus"),
            ProviderPreset("OpenRouter", "https://openrouter.ai/api/v1/", "openai/gpt-4o-mini"),
            ProviderPreset("SiliconFlow", "https://api.siliconflow.cn/v1/", "deepseek-ai/DeepSeek-V3"),
        )
        if (llmCoach) {
            val currentNormalized = runCatching { CoachEndpoint.normalize(Prefs.baseUrl) }.getOrNull()
            for (preset in presets) {
                val chip = Chip(this).apply {
                    text = preset.label
                    isCheckable = true
                    isChecked = currentNormalized == preset.baseUrl
                    setOnClickListener {
                        baseUrl.setText(preset.baseUrl)
                        model.setText(preset.model)
                        testResult.text = ""
                        if (apiKey.text.isNullOrBlank()) {
                            apiKey.requestFocus()
                        }
                    }
                }
                providerChips.addView(chip)
            }
        }

        fun updateModeViews(isLocalOnly: Boolean) {
            localModeHint.visibility = if (isLocalOnly) View.VISIBLE else View.GONE
            cloudConfigContainer.visibility = if (isLocalOnly) View.GONE else View.VISIBLE
            deepThink.isEnabled = !isLocalOnly
        }

        fun promptPrivacyConsent(onAccepted: () -> Unit, onDeclined: () -> Unit = {}) {
            AlertDialog.Builder(this)
                .setTitle(R.string.onboarding_step_privacy)
                .setMessage(R.string.onboarding_privacy_body)
                .setNeutralButton(R.string.open_privacy_policy) { _, _ ->
                    onDeclined()
                    startActivity(
                        Intent(this, LegalActivity::class.java)
                            .putExtra(LegalActivity.EXTRA_PAGE, LegalActivity.PAGE_PRIVACY),
                    )
                }
                .setNegativeButton(android.R.string.cancel) { _, _ -> onDeclined() }
                .setOnCancelListener { onDeclined() }
                .setPositiveButton(R.string.privacy_confirm_accept) { _, _ ->
                    Prefs.privacyAck = true
                    onAccepted()
                }
                .show()
        }

        val initialLocal = Prefs.forceFallbackCoach
        coachModeGroup.check(if (initialLocal) R.id.mode_local_only else R.id.mode_cloud_ai)
        updateModeViews(initialLocal)

        coachModeGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val wantLocal = checkedId == R.id.mode_local_only
            if (!wantLocal && !Prefs.privacyAck) {
                promptPrivacyConsent(
                    onAccepted = { updateModeViews(false) },
                    onDeclined = {
                        coachModeGroup.check(R.id.mode_local_only)
                        updateModeViews(true)
                    },
                )
            } else {
                updateModeViews(wantLocal)
            }
        }

        findViewById<MaterialButton>(R.id.btn_data).setOnClickListener {
            startActivity(Intent(this, DataActivity::class.java))
        }

        val codes = resources.getStringArray(R.array.language_codes)
        language.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            resources.getStringArray(R.array.language_names),
        )
        language.setSelection(codes.indexOf(Prefs.language).coerceAtLeast(0))

        baseUrl.setText(Prefs.baseUrl)
        apiKey.setText(Prefs.apiKey)
        model.setText(Prefs.model)
        screenMs.setText(Prefs.screenMs.toString())
        refineMs.setText(Prefs.refineMs.toString())
        deepThink.isChecked = Prefs.deepThink

        val engineSummary = findViewById<TextView>(R.id.engine_summary)
        val engineAdvanced = findViewById<LinearLayout>(R.id.engine_advanced_container)
        val btnEngineToggle = findViewById<MaterialButton>(R.id.btn_engine_toggle)
        fun refreshEngineSummary() {
            val s = (screenMs.text?.toString()?.toLongOrNull() ?: Prefs.DEFAULT_SCREEN_MS).coerceIn(50, 2000)
            val r = (refineMs.text?.toString()?.toLongOrNull() ?: Prefs.DEFAULT_REFINE_MS).coerceIn(100, 10000)
            engineSummary.text = getString(R.string.engine_default_summary, s, r)
        }
        fun setEngineExpanded(expanded: Boolean) {
            engineAdvanced.visibility = if (expanded) View.VISIBLE else View.GONE
            btnEngineToggle.setText(if (expanded) R.string.engine_advanced_hide else R.string.engine_advanced_show)
            refreshEngineSummary()
        }
        setEngineExpanded(Prefs.screenMs != Prefs.DEFAULT_SCREEN_MS || Prefs.refineMs != Prefs.DEFAULT_REFINE_MS)
        val toggleEngine = View.OnClickListener {
            setEngineExpanded(engineAdvanced.visibility != View.VISIBLE)
        }
        btnEngineToggle.setOnClickListener(toggleEngine)
        findViewById<View>(R.id.engine_header_row).setOnClickListener(toggleEngine)

        fun persistFields(): Boolean {
            if (llmCoach) {
                val isLocalOnly = coachModeGroup.checkedButtonId == R.id.mode_local_only
                if (isLocalOnly) {
                    Prefs.forceFallbackCoach = true
                    runCatching { CoachEndpoint.normalize(baseUrl.text?.toString().orEmpty()) }
                        .getOrNull()
                        ?.let { Prefs.baseUrl = it }
                    model.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { Prefs.model = it }
                    Prefs.apiKey = apiKey.text?.toString()?.trim().orEmpty()
                    Prefs.deepThink = deepThink.isChecked
                } else {
                    val url = runCatching { CoachEndpoint.normalize(baseUrl.text?.toString().orEmpty()) }.getOrNull()
                    if (url == null || model.text.isNullOrBlank()) {
                        Toast.makeText(this, R.string.endpoint_invalid, Toast.LENGTH_LONG).show()
                        return false
                    }
                    if (!Prefs.privacyAck) {
                        promptPrivacyConsent(onAccepted = {
                            if (persistFields()) {
                                Toast.makeText(this, getString(R.string.saved), Toast.LENGTH_SHORT).show()
                                finish()
                            }
                        })
                        return false
                    }
                    Prefs.baseUrl = url
                    Prefs.apiKey = apiKey.text?.toString()?.trim().orEmpty()
                    Prefs.model = model.text?.toString()?.trim().orEmpty()
                    Prefs.deepThink = deepThink.isChecked
                    Prefs.forceFallbackCoach = false
                }
            }
            Prefs.screenMs = (screenMs.text?.toString()?.toLongOrNull() ?: Prefs.DEFAULT_SCREEN_MS).coerceIn(50, 2000)
            Prefs.refineMs = (refineMs.text?.toString()?.toLongOrNull() ?: Prefs.DEFAULT_REFINE_MS).coerceIn(100, 10000)
            Prefs.language = codes.getOrNull(language.selectedItemPosition) ?: "system"
            Prefs.applyAppLocale()
            return true
        }

        findViewById<MaterialButton>(R.id.btn_test_connection).setOnClickListener {
            fun runConnectionTest() {
                if (!persistFields()) return
                if (!Prefs.hasApiKey()) {
                    Toast.makeText(this, getString(R.string.toast_need_key), Toast.LENGTH_SHORT).show()
                    return
                }
                findViewById<MaterialButton>(R.id.btn_test_connection).isEnabled = false
                testResult.text = getString(R.string.test_connection_running)
                lifecycleScope.launch {
                    try {
                        val (url, key) = CoachEndpoint.resolve(this@SettingsActivity)
                        val coach = LlmCoach(url, key, Prefs.model, Prefs.deepThink)
                        val msg = coach.testConnection()
                        testResult.text = msg
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val reason = when {
                            e.message == "HTTP 401" || e.message == "HTTP 403" -> getString(R.string.api_auth_error)
                            e.message == "HTTP 429" -> getString(R.string.api_quota_error)
                            else -> getString(R.string.api_network_error)
                        }
                        testResult.text = getString(R.string.test_connection_fail, reason)
                    } finally {
                        findViewById<MaterialButton>(R.id.btn_test_connection).isEnabled = true
                    }
                }
            }
            if (!Prefs.privacyAck) {
                promptPrivacyConsent(onAccepted = { runConnectionTest() })
            } else {
                runConnectionTest()
            }
        }

        findViewById<MaterialButton>(R.id.btn_privacy).setOnClickListener {
            startActivity(
                Intent(this, LegalActivity::class.java)
                    .putExtra(LegalActivity.EXTRA_PAGE, LegalActivity.PAGE_PRIVACY),
            )
        }
        findViewById<MaterialButton>(R.id.btn_source_offer).setOnClickListener {
            startActivity(
                Intent(this, LegalActivity::class.java)
                    .putExtra(LegalActivity.EXTRA_PAGE, LegalActivity.PAGE_SOURCE),
            )
        }

        findViewById<MaterialButton>(R.id.btn_save).setOnClickListener {
            if (!persistFields()) return@setOnClickListener
            Toast.makeText(this, getString(R.string.saved), Toast.LENGTH_SHORT).show()
            finish()
        }
    }

}
