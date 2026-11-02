package com.mission9lab.chessreview

import android.content.Intent
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.mission9lab.chessreview.llm.LlmCoach
import com.mission9lab.chessreview.llm.CoachEndpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {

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
        val forceFallback = findViewById<MaterialSwitch>(R.id.force_fallback)
        val language = findViewById<Spinner>(R.id.language)
        val testResult = findViewById<TextView>(R.id.test_result)

        // cn (domestic-store) build compiles the whole cloud section out of the UI.
        val llmCoach = BuildConfig.LLM_COACH_ENABLED
        if (!llmCoach) {
            toolbar.setTitle(R.string.settings_title_local)
            findViewById<com.google.android.material.card.MaterialCardView>(R.id.card_cloud).visibility =
                android.view.View.GONE
            findViewById<MaterialSwitch>(R.id.deep_think).visibility = android.view.View.GONE
            findViewById<TextView>(R.id.api_key_note).visibility = android.view.View.GONE
            Prefs.forceFallbackCoach = true
        }

        forceFallback.isChecked = Prefs.forceFallbackCoach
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

        fun persistFields(): Boolean {
            if (llmCoach) {
                val url = runCatching { CoachEndpoint.normalize(baseUrl.text?.toString().orEmpty()) }.getOrNull()
                if (url == null || model.text.isNullOrBlank()) {
                    Toast.makeText(this, R.string.endpoint_invalid, Toast.LENGTH_LONG).show()
                    return false
                }
                if (!forceFallback.isChecked && !Prefs.privacyAck) {
                    startActivity(Intent(this, OnboardingActivity::class.java))
                    return false
                }
                Prefs.baseUrl = url
                Prefs.apiKey = apiKey.text?.toString()?.trim().orEmpty()
                Prefs.model = model.text?.toString()?.trim().orEmpty()
                Prefs.deepThink = deepThink.isChecked
                Prefs.forceFallbackCoach = forceFallback.isChecked
            }
            Prefs.screenMs = (screenMs.text?.toString()?.toLongOrNull() ?: Prefs.DEFAULT_SCREEN_MS).coerceIn(50, 2000)
            Prefs.refineMs = (refineMs.text?.toString()?.toLongOrNull() ?: Prefs.DEFAULT_REFINE_MS).coerceIn(100, 10000)
            Prefs.language = codes.getOrNull(language.selectedItemPosition) ?: "system"
            Prefs.applyAppLocale()
            return true
        }

        findViewById<MaterialButton>(R.id.btn_test_connection).setOnClickListener {
            if (!Prefs.privacyAck) {
                Toast.makeText(this, getString(R.string.onboarding_need_privacy), Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (!persistFields()) return@setOnClickListener
            if (!Prefs.hasApiKey()) {
                Toast.makeText(this, getString(R.string.toast_need_key), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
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
