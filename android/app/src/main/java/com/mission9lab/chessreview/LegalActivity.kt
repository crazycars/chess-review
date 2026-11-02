package com.mission9lab.chessreview

import android.os.Bundle
import android.webkit.WebView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar

/** In-app viewer for privacy policy and GPL source-offer notes (bundled HTML assets). */
class LegalActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_legal)

        val page = intent.getStringExtra(EXTRA_PAGE) ?: PAGE_PRIVACY
        val title = when (page) {
            PAGE_SOURCE -> getString(R.string.legal_source_title)
            else -> getString(R.string.legal_privacy_title)
        }
        val asset = when (page) {
            PAGE_SOURCE -> "legal/source-offer.html"
            else -> "legal/privacy.html"
        }

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.title = title
        applySystemBarInsets(findViewById(R.id.root), toolbar)
        toolbar.setNavigationOnClickListener { finish() }

        val web = findViewById<WebView>(R.id.web)
        web.settings.javaScriptEnabled = false
        web.loadUrl("file:///android_asset/$asset")
    }

    companion object {
        const val EXTRA_PAGE = "page"
        const val PAGE_PRIVACY = "privacy"
        const val PAGE_SOURCE = "source"
    }
}
