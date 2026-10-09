package com.mission9lab.chessreview

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.appbar.MaterialToolbar

/**
 * targetSdk 35 forces edge-to-edge on Android 15+: statusBarColor is ignored and
 * content is laid out under the system bars, which made the toolbar title and
 * menu icons collide with the status-bar clock and Wi-Fi icon. Keep the intended
 * look by letting the toolbar's primary color extend under the status bar (top
 * padding) while padding the rest of the content away from system bars and the
 * keyboard (adjustResize no longer resizes on its own under edge-to-edge).
 */
fun applySystemBarInsets(root: View, toolbar: MaterialToolbar) {
    ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
        val bars = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
        toolbar.updatePadding(top = bars.top)
        root.updatePadding(
            left = bars.left,
            right = bars.right,
            bottom = maxOf(bars.bottom, ime.bottom),
        )
        WindowInsetsCompat.CONSUMED
    }
}
