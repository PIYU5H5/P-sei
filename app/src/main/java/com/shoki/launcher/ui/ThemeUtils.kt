package com.shoki.launcher.ui

import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import com.shoki.launcher.R
import com.shoki.launcher.data.Prefs

/**
 * Shared theme and night-mode resolution across Activities, Application, and overlay services.
 */
object ThemeUtils {

    fun resolveThemeResId(context: Context, prefs: Prefs): Int {
        val themeToApply = if (!prefs.isProUser) Prefs.THEME_DARK else prefs.theme
        return when (themeToApply) {
            Prefs.THEME_SEPIA -> R.style.Theme_Shoki_Sepia
            Prefs.THEME_FOREST -> R.style.Theme_Shoki_Forest
            Prefs.THEME_CHARCOAL -> R.style.Theme_Shoki_Charcoal
            Prefs.THEME_CYBER -> R.style.Theme_Shoki_Cyber
            Prefs.THEME_LIGHT -> R.style.Theme_Shoki_Light
            Prefs.THEME_SYSTEM -> {
                val isNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
                if (isNight) R.style.Theme_Shoki_Dark else R.style.Theme_Shoki_Light
            }
            else -> R.style.Theme_Shoki_Dark
        }
    }

    fun applyNightMode(prefs: Prefs) {
        val themeToApply = if (!prefs.isProUser) Prefs.THEME_DARK else prefs.theme
        when (themeToApply) {
            Prefs.THEME_LIGHT, Prefs.THEME_SEPIA ->
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
            Prefs.THEME_SYSTEM ->
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
            else ->
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        }
    }
}
