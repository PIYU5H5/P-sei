package com.psei.launcher.ui

import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Utility functions for robust edge-to-edge window insets handling.
 * Specifically handles display cutouts/notches, hidden transient status bar mode,
 * and gesture navigation bar / 3-button nav without clipping or vertical layout jumping.
 */
object InsetsUtils {

    /**
     * Applies system status bar and display cutout insets as top padding (stable across hidden
     * vs transient status bar states), and system navigation bar insets as bottom padding.
     */
    fun applySystemWindowInsets(
        topView: View?,
        bottomView: View? = null,
        onInsetsApplied: ((insets: Insets) -> Unit)? = null
    ) {
        val targetView = topView ?: bottomView ?: return

        ViewCompat.setOnApplyWindowInsetsListener(targetView) { _, windowInsets ->
            val stableStatusInsets = windowInsets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())
            val cutoutInsets = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val navInsets = windowInsets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val resolvedTop = maxOf(stableStatusInsets.top, cutoutInsets.top)
            val combined = Insets.of(navInsets.left, resolvedTop, navInsets.right, navInsets.bottom)

            topView?.setPadding(
                topView.paddingLeft,
                resolvedTop,
                topView.paddingRight,
                topView.paddingBottom
            )

            bottomView?.setPadding(
                bottomView.paddingLeft,
                bottomView.paddingTop,
                bottomView.paddingRight,
                navInsets.bottom
            )

            onInsetsApplied?.invoke(combined)
            windowInsets
        }
    }

    /**
     * Hides or shows the top status/notification bar cleanly.
     * When hidden, uses BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE so swiping down from the top
     * reveals the notification bar transiently without shifting layout, and keeps notch cutout space seamless.
     */
    fun applyStatusBarBehavior(window: Window, hideStatusBar: Boolean, backgroundColor: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val isLightBg = ColorUtils.calculateLuminance(backgroundColor) > 0.5
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.isAppearanceLightStatusBars = isLightBg
        controller.isAppearanceLightNavigationBars = isLightBg
        if (hideStatusBar) {
            controller.hide(WindowInsetsCompat.Type.statusBars())
        } else {
            controller.show(WindowInsetsCompat.Type.statusBars())
        }
    }
}


