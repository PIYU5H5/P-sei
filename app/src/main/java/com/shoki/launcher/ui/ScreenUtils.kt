package com.shoki.launcher.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.pm.ActivityInfo
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * Responsive screen-size utilities for phones, foldables, and tablets (600dp+ / 720dp+).
 */
object ScreenUtils {

    fun isTablet(context: Context): Boolean {
        return context.resources.configuration.smallestScreenWidthDp >= 600
    }

    /**
     * Allows free rotation (portrait & landscape) on tablets and unfolded large screens
     * while keeping phones locked to portrait.
     */
    fun applyOrientationPolicy(activity: Activity) {
        val target = if (isTablet(activity)) {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        if (activity.requestedOrientation != target) {
            activity.requestedOrientation = target
        }
    }

    /**
     * Returns an appropriate modal dialog width: MATCH_PARENT on phones,
     * capped to [maxWidthDp] on tablets so modals remain legible and balanced.
     */
    fun getDialogWidth(context: Context, maxWidthDp: Int = 520): Int {
        val resources = context.resources
        val screenWidthDp = resources.configuration.screenWidthDp
        if (screenWidthDp < 600) {
            return ViewGroup.LayoutParams.MATCH_PARENT
        }
        val density = resources.displayMetrics.density
        val maxPx = (maxWidthDp * density).toInt()
        val eightyFivePercent = (resources.displayMetrics.widthPixels * 0.85f).toInt()
        return minOf(eightyFivePercent, maxPx)
    }

    /**
     * Sizes a full-screen picker dialog on phones, or a centered floating sheet on tablets.
     */
    fun applyPickerDialogWindowSize(dialog: Dialog, context: Context, maxWidthDp: Int = 620) {
        val window = dialog.window ?: return
        val resources = context.resources
        val screenWidthDp = resources.configuration.screenWidthDp
        if (screenWidthDp < 600) {
            window.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        } else {
            val density = resources.displayMetrics.density
            val targetWidth = minOf(
                (resources.displayMetrics.widthPixels * 0.85f).toInt(),
                (maxWidthDp * density).toInt()
            )
            val targetHeight = (resources.displayMetrics.heightPixels * 0.82f).toInt()
            window.setLayout(targetWidth, targetHeight)
        }
    }

    /**
     * Constrains a view's width to [maxWidthDp] and centers it horizontally when the screen
     * is wider than [maxWidthDp], resetting to MATCH_PARENT on narrower screens or split-screen.
     */
    fun applyResponsiveMaxWidth(view: View, maxWidthDp: Int = 680) {
        val resources = view.resources
        val screenWidthDp = resources.configuration.screenWidthDp
        val lp = view.layoutParams ?: return
        val targetWidth = if (screenWidthDp > maxWidthDp) {
            (maxWidthDp * resources.displayMetrics.density).toInt()
        } else {
            ViewGroup.LayoutParams.MATCH_PARENT
        }

        var changed = false
        if (lp.width != targetWidth) {
            lp.width = targetWidth
            changed = true
        }
        when (lp) {
            is LinearLayout.LayoutParams -> {
                if (lp.gravity != Gravity.CENTER_HORIZONTAL) {
                    lp.gravity = Gravity.CENTER_HORIZONTAL
                    changed = true
                }
            }
            is FrameLayout.LayoutParams -> {
                val baseGravity = lp.gravity and Gravity.VERTICAL_GRAVITY_MASK
                val newGravity = baseGravity or Gravity.CENTER_HORIZONTAL
                if (lp.gravity != newGravity) {
                    lp.gravity = newGravity
                    changed = true
                }
            }
        }
        if (changed) {
            view.layoutParams = lp
        }
    }
}
