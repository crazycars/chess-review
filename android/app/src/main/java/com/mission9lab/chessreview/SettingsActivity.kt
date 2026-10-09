package com.mission9lab.chessreview

import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText

class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        Prefs.init(this)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        applySystemBarInsets(findViewById(R.id.root), toolbar)
        toolbar.setNavigationOnClickListener { finish() }

        val baseUrl = findViewById<TextInputEditText>(R.id.base_url)
        val apiKey = findViewById<TextInputEditText>(R.id.api_key)
        val model = findViewById<TextInputEditText>(R.id.model)
        val screenMs = findViewById<TextInputEditText>(R.id.screen_ms)
        val refineMs = findViewById<TextInputEditText>(R.id.refine_ms)
        val deepThink = findViewById<MaterialSwitch>(R.id.deep_think)
        val language = findViewById<Spinner>(R.id.language)

        val codes = resources.getStringArray(R.array.language_codes)
        language.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            resources.getStringArray(R.array.language_names))
        language.setSelection(codes.indexOf(Prefs.language).coerceAtLeast(0))

        baseUrl.setText(Prefs.baseUrl)
        apiKey.setText(Prefs.apiKey)
        model.setText(Prefs.model)
        screenMs.setText(Prefs.screenMs.toString())
        refineMs.setText(Prefs.refineMs.toString())
        deepThink.isChecked = Prefs.deepThink

        findViewById<MaterialButton>(R.id.btn_save).setOnClickListener {
            val url = baseUrl.text?.toString()?.trim().orEmpty()
            if (!url.startsWith("https://") && !url.startsWith("http://")) {
                Toast.makeText(this, getString(R.string.bad_url), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Prefs.baseUrl = url
            Prefs.apiKey = apiKey.text?.toString()?.trim().orEmpty()
            Prefs.model = model.text?.toString()?.trim().orEmpty()
            Prefs.screenMs = (screenMs.text?.toString()?.toLongOrNull() ?: Prefs.DEFAULT_SCREEN_MS).coerceAtLeast(50)
            Prefs.refineMs = (refineMs.text?.toString()?.toLongOrNull() ?: Prefs.DEFAULT_REFINE_MS).coerceAtLeast(100)
            Prefs.deepThink = deepThink.isChecked
            Prefs.language = codes.getOrNull(language.selectedItemPosition) ?: "system"
            Prefs.applyAppLocale()
            Toast.makeText(this, getString(R.string.saved), Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
