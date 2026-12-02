package com.mission9lab.chessreview

import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton

/**
 * Minimal first-run welcome: offline-first Stockfish 19 introduction + optional sample PGN.
 * Cloud AI remains opt-in anytime via Settings (which prompts privacy consent inline).
 */
class OnboardingActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_onboarding)
        Prefs.init(this)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        applySystemBarInsets(findViewById(R.id.root), toolbar)

        if (!BuildConfig.LLM_COACH_ENABLED) {
            findViewById<TextView>(R.id.onboarding_body).setText(R.string.onboarding_body_local)
            findViewById<TextView>(R.id.step_sample_title).setText(R.string.onboarding_step_sample_local)
        }

        findViewById<MaterialButton>(R.id.btn_sample).setOnClickListener {
            finishOnboarding(loadSample = true)
        }
        findViewById<MaterialButton>(R.id.btn_done).setOnClickListener {
            finishOnboarding(loadSample = false)
        }
    }

    private fun finishOnboarding(loadSample: Boolean) {
        if (!Prefs.privacyAck) {
            Prefs.forceFallbackCoach = true
        }
        Prefs.onboardingDone = true
        setResult(RESULT_OK, Intent().putExtra(EXTRA_LOAD_SAMPLE, loadSample))
        finish()
    }

    companion object {
        const val EXTRA_LOAD_SAMPLE = "load_sample"
    }
}
