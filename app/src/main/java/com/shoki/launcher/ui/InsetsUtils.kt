package com.shoki.launcher.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.shoki.launcher.R
import java.util.WeakHashMap

/**
 * Utility functions for robust edge-to-edge window insets handling.
 * Specifically handles display cutouts/notches, hidden transient status bar mode,
 * dialog status-bar preservation, and gesture/3-button navigation bars without layout jumping.
 */
object InsetsUtils {

    private class GuardState(
        var shouldHideStatusBar: () -> Boolean,
        var allowTemporaryUntilMs: Long = 0L,
        var wasImeVisible: Boolean = false,
        var installed: Boolean = false,
        var rehideRunnable: Runnable? = null,
        var lastHideStatusBar: Boolean? = null,
        var lastLightBg: Boolean? = null,
        var behaviorConfigured: Boolean = false
    )

    private val windowGuards = WeakHashMap<View, GuardState>()

    fun resolveThemeBackgroundColor(context: Context): Int {
        val tv = TypedValue()
        return if (context.theme.resolveAttribute(R.attr.launcherBackground, tv, true)) {
            tv.data
        } else {
            Color.BLACK
        }
    }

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
     * Caches per-window attributes and light-bar state to avoid triggering WindowManager relayout
     * IPCs or SystemUI bar fights during 120Hz Home/Recents gesture transitions.
     */
    fun applyStatusBarBehavior(
        window: Window,
        hideStatusBar: Boolean,
        backgroundColor: Int = resolveThemeBackgroundColor(window.context),
        force: Boolean = false
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val attrs = window.attributes
            if (attrs.layoutInDisplayCutoutMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES) {
                attrs.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                window.attributes = attrs
            }
        }
        val decorView = window.decorView
        val state = windowGuards[decorView] ?: GuardState({ hideStatusBar }).also {
            windowGuards[decorView] = it
        }
        val isLightBg = ColorUtils.calculateLuminance(backgroundColor) > 0.5
        val statusCurrentlyVisible = ViewCompat.getRootWindowInsets(decorView)
            ?.isVisible(WindowInsetsCompat.Type.statusBars())

        if (!force && state.lastHideStatusBar == hideStatusBar && state.lastLightBg == isLightBg) {
            if (hideStatusBar && statusCurrentlyVisible == false) return
            if (!hideStatusBar && statusCurrentlyVisible == true) return
        }

        val controller = WindowCompat.getInsetsController(window, decorView)
        if (!state.behaviorConfigured || force) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            state.behaviorConfigured = true
        }
        if (state.lastLightBg != isLightBg || force) {
            controller.isAppearanceLightStatusBars = isLightBg
            controller.isAppearanceLightNavigationBars = isLightBg
            state.lastLightBg = isLightBg
        }

        state.lastHideStatusBar = hideStatusBar
        if (hideStatusBar) {
            if (force || statusCurrentlyVisible != false) {
                controller.hide(WindowInsetsCompat.Type.statusBars())
            }
        } else {
            state.rehideRunnable?.let { decorView.removeCallbacks(it) }
            if (force || statusCurrentlyVisible != true) {
                controller.show(WindowInsetsCompat.Type.statusBars())
            }
        }
    }

    /**
     * Installs a non-destructive guard on [window]'s decorView so keyboard (IME) dismissal,
     * dialog closures, or OEM SystemUI resets never leave the notification bar stuck visible
     * when [shouldHide] is true and the user has not swiped down.
     */
    fun attachStatusBarGuard(window: Window, shouldHide: () -> Boolean) {
        val decorView = window.decorView
        val state = windowGuards[decorView] ?: GuardState(shouldHide).also {
            windowGuards[decorView] = it
        }
        state.shouldHideStatusBar = shouldHide
        if (state.installed) return
        state.installed = true

        fun scheduleRehide(delayMs: Long) {
            state.rehideRunnable?.let { decorView.removeCallbacks(it) }
            val runnable = Runnable {
                if (state.shouldHideStatusBar() &&
                    decorView.hasWindowFocus() &&
                    SystemClock.elapsedRealtime() >= state.allowTemporaryUntilMs
                ) {
                    applyStatusBarBehavior(window, hideStatusBar = true, force = true)
                }
            }
            state.rehideRunnable = runnable
            decorView.postDelayed(runnable, delayMs)
        }

        decorView.setOnApplyWindowInsetsListener { view, insets ->
            val result = view.onApplyWindowInsets(insets)
            if (!view.hasWindowFocus()) {
                // Do not track external IME sessions (e.g. notification RemoteInput replies)
                // or fight SystemUI while the notification shade / another window holds focus.
                state.rehideRunnable?.let { decorView.removeCallbacks(it) }
                state.wasImeVisible = false
                return@setOnApplyWindowInsetsListener result
            }

            val compat = WindowInsetsCompat.toWindowInsetsCompat(insets, view)
            val imeVisible = compat.isVisible(WindowInsetsCompat.Type.ime())
            val imeJustClosed = state.wasImeVisible && !imeVisible
            state.wasImeVisible = imeVisible

            if (state.shouldHideStatusBar() &&
                !imeVisible &&
                SystemClock.elapsedRealtime() >= state.allowTemporaryUntilMs
            ) {
                val statusVisible = compat.isVisible(WindowInsetsCompat.Type.statusBars())
                if (imeJustClosed) {
                    scheduleRehide(120L)
                } else if (statusVisible) {
                    scheduleRehide(280L)
                }
            }
            result
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            @Suppress("DEPRECATION")
            decorView.setOnSystemUiVisibilityChangeListener { visibility ->
                val isFullscreenHidden = (visibility and View.SYSTEM_UI_FLAG_FULLSCREEN) != 0
                if (!isFullscreenHidden &&
                    state.shouldHideStatusBar() &&
                    decorView.hasWindowFocus() &&
                    SystemClock.elapsedRealtime() >= state.allowTemporaryUntilMs
                ) {
                    scheduleRehide(1200L)
                }
            }
        }
    }

    /**
     * Temporarily reveals the hidden notification/status bar for [durationMs] (e.g. on swipe-down
     * fallback when OEM restricts StatusBarManager expansion), then hides it automatically.
     */
    fun temporarilyRevealStatusBar(
        window: Window,
        durationMs: Long = 3500L,
        shouldRehide: () -> Boolean
    ) {
        val decorView = window.decorView
        val state = windowGuards[decorView] ?: GuardState(shouldRehide).also {
            windowGuards[decorView] = it
        }
        state.shouldHideStatusBar = shouldRehide
        state.allowTemporaryUntilMs = SystemClock.elapsedRealtime() + durationMs
        state.rehideRunnable?.let { decorView.removeCallbacks(it) }

        val controller = WindowCompat.getInsetsController(window, decorView)
        controller.show(WindowInsetsCompat.Type.statusBars())

        val runnable = Runnable {
            if (state.shouldHideStatusBar() && decorView.hasWindowFocus()) {
                applyStatusBarBehavior(window, hideStatusBar = true, force = true)
            }
        }
        state.rehideRunnable = runnable
        decorView.postDelayed(runnable, durationMs)
    }

    /**
     * Shows a Dialog while keeping the top notification bar hidden whenever [hideStatusBar] is true
     * so opening menus/popups never flashes the status bar back into view.
     */
    fun showDialogPreservingStatusBar(dialog: Dialog, hideStatusBar: Boolean) {
        val bgColor = resolveThemeBackgroundColor(dialog.context)
        dialog.window?.let { applyStatusBarBehavior(it, hideStatusBar, bgColor) }
        dialog.setOnShowListener { shown ->
            (shown as? Dialog)?.window?.let { applyStatusBarBehavior(it, hideStatusBar, bgColor) }
        }
        dialog.show()
        dialog.window?.let { applyStatusBarBehavior(it, hideStatusBar, bgColor) }
    }
}
