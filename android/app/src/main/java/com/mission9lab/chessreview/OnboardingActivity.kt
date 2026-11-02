package com.mission9lab.chessreview

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox

/**
 * First-run wizard: product pitch, privacy disclosure, optional API setup, sample PGN.
 * Store strategy A: primary path is local engine; cloud AI is optional BYOK.
 */
class OnboardingActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_onboarding)
        Prefs.init(this)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        applySystemBarInsets(findViewById(R.id.root), toolbar)

        val privacyAck = findViewById<MaterialCheckBox>(R.id.privacy_ack)
        // cn (domestic-store) build has no cloud path at all: the BYO-AI acknowledgment,
        // the optional API setup step and every static cloud mention are removed.
        if (!BuildConfig.LLM_COACH_ENABLED) {
            privacyAck.visibility = android.view.View.GONE
            findViewById<android.widget.TextView>(R.id.onboarding_body).setText(R.string.onboarding_body_local)
            findViewById<android.widget.TextView>(R.id.step_privacy_title).visibility = android.view.View.GONE
            findViewById<android.widget.TextView>(R.id.step_privacy_body).visibility = android.view.View.GONE
            findViewById<android.widget.TextView>(R.id.step_api_title).visibility = android.view.View.GONE
            findViewById<android.widget.TextView>(R.id.step_api_body).visibility = android.view.View.GONE
            findViewById<android.widget.TextView>(R.id.step_sample_title).setText(R.string.onboarding_step_sample_local)
            findViewById<MaterialButton>(R.id.btn_setup_api).visibility = android.view.View.GONE
            findViewById<MaterialButton>(R.id.btn_skip).visibility = android.view.View.GONE
        }
        privacyAck.isChecked = Prefs.privacyAck
        privacyAck.setOnCheckedChangeListener { _, checked -> Prefs.privacyAck = checked }

        findViewById<MaterialButton>(R.id.btn_privacy).setOnClickListener {
            startActivity(Intent(this, LegalActivity::class.java).putExtra(LegalActivity.EXTRA_PAGE, LegalActivity.PAGE_PRIVACY))
        }
        findViewById<MaterialButton>(R.id.btn_setup_api).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<MaterialButton>(R.id.btn_sample).setOnClickListener {
            finishEngineOnly(loadSample = true)
        }
        // Primary CTA: local engine. Cloud AI remains optional via settings.
        findViewById<MaterialButton>(R.id.btn_done).setOnClickListener {
            finishEngineOnly(loadSample = false)
        }
        findViewById<MaterialButton>(R.id.btn_skip).setOnClickListener {
            if (BuildConfig.LLM_COACH_ENABLED) {
                if (!privacyAck.isChecked) {
                    Toast.makeText(this, getString(R.string.onboarding_need_privacy), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                Prefs.privacyAck = true
                Prefs.forceFallbackCoach = false
            } else {
                Prefs.privacyAck = false
                Prefs.forceFallbackCoach = true
            }
            Prefs.onboardingDone = true
            setResult(RESULT_OK)
            finish()
        }
    }

    private fun finishEngineOnly(loadSample: Boolean) {
        Prefs.privacyAck = false
        Prefs.forceFallbackCoach = true
        Prefs.onboardingDone = true
        setResult(RESULT_OK, Intent().putExtra(EXTRA_LOAD_SAMPLE, loadSample))
        finish()
    }

    companion object {
        const val EXTRA_LOAD_SAMPLE = "load_sample"
    }
}
