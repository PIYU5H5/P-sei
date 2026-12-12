package com.shoki.launcher

import android.Manifest
import android.app.Dialog
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import com.shoki.launcher.billing.BillingManager
import com.shoki.launcher.data.AppModel
import com.shoki.launcher.data.AppRepository
import com.shoki.launcher.data.Prefs
import com.shoki.launcher.data.UsageHelper
import com.shoki.launcher.databinding.ActivitySettingsBinding
import com.shoki.launcher.databinding.DialogAppPickerBinding
import com.shoki.launcher.databinding.DialogDuolingoEditBinding
import com.shoki.launcher.databinding.DialogShokiProBinding
import com.shoki.launcher.service.AppLimitMonitorService
import com.shoki.launcher.ui.AppLimitDialogHelper
import com.shoki.launcher.ui.AppListAdapter
import com.shoki.launcher.ui.BugReportHelper
import com.shoki.launcher.ui.HomeRoleHelper
import com.shoki.launcher.ui.InsetsUtils

/**
 * Text-only minimalist settings screen.
 * Persists all configuration with SharedPreferences.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: Prefs
    private lateinit var appRepo: AppRepository
    private var currentAppliedTheme: String = ""
    private var isBindingUiState = false
    private var activeProDialog: Dialog? = null
    private var activeBugDialog: Dialog? = null
    private var defaultHomeRequestSentAt = 0L

    private val defaultHomeRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (HomeRoleHelper.isDefaultHome(this)) {
            Toast.makeText(this, "Shoki is now your default launcher", Toast.LENGTH_SHORT).show()
            updateUiState()
        } else {
            val elapsed = SystemClock.elapsedRealtime() - defaultHomeRequestSentAt
            if (defaultHomeRequestSentAt > 0L && elapsed < 250L) {
                HomeRoleHelper.openSystemHomeSettings(this)
            }
        }
        defaultHomeRequestSentAt = 0L
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            AppLimitMonitorService.syncMonitoringState(this)
        }
    }

    private val hiddenAppsAuthLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            startActivity(Intent(this, HiddenAppsActivity::class.java))
        } else {
            Toast.makeText(this, "Authentication required to view hidden apps", Toast.LENGTH_SHORT).show()
        }
    }

    private fun applyCustomTheme() {
        val themeToApply = if (!prefs.isProUser) Prefs.THEME_DARK else prefs.theme
        when (themeToApply) {
            Prefs.THEME_SEPIA -> setTheme(R.style.Theme_Shoki_Sepia)
            Prefs.THEME_FOREST -> setTheme(R.style.Theme_Shoki_Forest)
            Prefs.THEME_CHARCOAL -> setTheme(R.style.Theme_Shoki_Charcoal)
            Prefs.THEME_CYBER -> setTheme(R.style.Theme_Shoki_Cyber)
            Prefs.THEME_LIGHT -> setTheme(R.style.Theme_Shoki_Light)
            else -> setTheme(R.style.Theme_Shoki_Dark)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = Prefs.getInstance(this)
        currentAppliedTheme = prefs.theme
        applyCustomTheme()
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        appRepo = AppRepository.getInstance(this)

        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupInsets()
        InsetsUtils.applyStatusBarBehavior(window, prefs.hideStatusBar)
        InsetsUtils.attachStatusBarGuard(window) { prefs.hideStatusBar }
        setupListeners()
        updateUiState()
    }

    override fun onResume() {
        super.onResume()
        InsetsUtils.applyStatusBarBehavior(window, prefs.hideStatusBar)
        updateUiState()
        AppLimitMonitorService.syncMonitoringState(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            InsetsUtils.applyStatusBarBehavior(window, prefs.hideStatusBar)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        activeProDialog?.dismiss()
        activeProDialog = null
        activeBugDialog?.dismiss()
        activeBugDialog = null
    }

    private fun setupInsets() {
        InsetsUtils.applySystemWindowInsets(
            topView = binding.settingsHeader,
            bottomView = binding.settingsContent
        )
    }

    private fun setupListeners() {
        binding.btnBack.setOnClickListener {
            finish()
        }

        // Shoki Pro Showcase Card
        binding.cardShokiPro.setOnClickListener {
            showProShowcaseDialog()
        }

        // Set as Default Launcher
        binding.rowDefaultLauncher.setOnClickListener {
            openDefaultLauncherSettings()
        }

        // Home Slots Count
        binding.rowHomeSlotsCount.setOnClickListener {
            showSlotsCountDialog()
        }

        // Theme
        binding.rowTheme.setOnClickListener {
            showThemeDialog()
        }

        // Text Size
        binding.rowTextSize.setOnClickListener {
            showTextSizeDialog()
        }

        // Text Alignment
        binding.rowAppAlignment.setOnClickListener {
            showAppAlignmentDialog()
        }

        // Hide Notification / Status Bar
        binding.switchHideStatusBar.setOnCheckedChangeListener { _, isChecked ->
            if (isBindingUiState) return@setOnCheckedChangeListener
            prefs.hideStatusBar = isChecked
            InsetsUtils.applyStatusBarBehavior(window, isChecked)
        }
        binding.rowHideStatusBar.setOnClickListener {
            binding.switchHideStatusBar.toggle()
        }

        // Widgets: Calendar Toggle (Pro)
        binding.switchCalendarWidget.setOnCheckedChangeListener { buttonView, isChecked ->
            if (isBindingUiState) return@setOnCheckedChangeListener
            if (isChecked && !prefs.isProUser) {
                buttonView.isChecked = false
                showProShowcaseDialog("Google Calendar events widget is a Shoki Pro feature.")
                return@setOnCheckedChangeListener
            }
            prefs.showCalendarWidget = isChecked
            updateUiState()
        }
        binding.rowCalendarWidget.setOnClickListener {
            if (!prefs.isProUser) {
                showProShowcaseDialog("Google Calendar events widget is a Shoki Pro feature.")
                return@setOnClickListener
            }
            binding.switchCalendarWidget.toggle()
        }

        // Widgets: Duolingo Toggle (Pro)
        binding.switchDuolingoWidget.setOnCheckedChangeListener { buttonView, isChecked ->
            if (isBindingUiState) return@setOnCheckedChangeListener
            if (isChecked && !prefs.isProUser) {
                buttonView.isChecked = false
                showProShowcaseDialog("Duolingo streak widget is a Shoki Pro feature.")
                return@setOnCheckedChangeListener
            }
            prefs.showDuolingoWidget = isChecked
            updateUiState()
        }
        binding.rowDuolingoWidget.setOnClickListener {
            if (!prefs.isProUser) {
                showProShowcaseDialog("Duolingo streak widget is a Shoki Pro feature.")
                return@setOnClickListener
            }
            binding.switchDuolingoWidget.toggle()
        }

        // Widgets: Duolingo Streak Editor (Pro)
        binding.rowDuolingoStreak.setOnClickListener {
            if (!prefs.isProUser) {
                showProShowcaseDialog("Duolingo streak tracking is a Shoki Pro feature.")
                return@setOnClickListener
            }
            showDuolingoEditDialog()
        }

        // Widgets: Duolingo Auto-Sync Notification Settings (Pro)
        binding.rowDuolingoAutoSync.setOnClickListener {
            if (!prefs.isProUser) {
                showProShowcaseDialog("Duolingo notification auto-sync is a Shoki Pro feature.")
                return@setOnClickListener
            }
            try {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            } catch (e: Exception) {
                Toast.makeText(this, "Could not open Notification Access settings", Toast.LENGTH_SHORT).show()
            }
        }

        // Widgets: Daily Focus / Intent
        binding.switchDailyIntent.setOnCheckedChangeListener { _, isChecked ->
            if (isBindingUiState) return@setOnCheckedChangeListener
            prefs.showDailyIntent = isChecked
            updateUiState()
        }
        binding.rowDailyIntent.setOnClickListener {
            binding.switchDailyIntent.toggle()
        }

        // Widgets: Daily Screen-Time Glance
        binding.switchScreenTimeGlance.setOnCheckedChangeListener { _, isChecked ->
            if (isBindingUiState) return@setOnCheckedChangeListener
            if (isChecked && !UsageHelper.hasUsagePermission(this)) {
                Toast.makeText(this, R.string.screen_time_permission_toast, Toast.LENGTH_LONG).show()
                UsageHelper.openUsageAccessSettings(this)
            }
            prefs.showScreenTimeGlance = isChecked
            updateUiState()
        }
        binding.rowScreenTimeGlance.setOnClickListener {
            binding.switchScreenTimeGlance.toggle()
        }

        // Search Bar Position
        binding.rowSearchBarPosition.setOnClickListener {
            showSearchBarPositionDialog()
        }

        // Auto Open Keyboard
        binding.switchAutoKeyboard.setOnCheckedChangeListener { _, isChecked ->
            if (isBindingUiState) return@setOnCheckedChangeListener
            prefs.autoOpenKeyboard = isChecked
        }
        binding.rowAutoKeyboard.setOnClickListener {
            binding.switchAutoKeyboard.toggle()
        }

        // Auto Launch Single Result (Pro)
        binding.switchAutoLaunch.setOnCheckedChangeListener { buttonView, isChecked ->
            if (isBindingUiState) return@setOnCheckedChangeListener
            if (isChecked && !prefs.isProUser) {
                buttonView.isChecked = false
                showProShowcaseDialog("Auto-launch single search result is a Shoki Pro feature.")
                return@setOnCheckedChangeListener
            }
            prefs.autoLaunchSingleResult = isChecked
            updateUiState()
        }
        binding.rowAutoLaunch.setOnClickListener {
            if (!prefs.isProUser) {
                showProShowcaseDialog("Auto-launch single search result is a Shoki Pro feature.")
                return@setOnClickListener
            }
            binding.switchAutoLaunch.toggle()
        }

        // Manage Hidden Apps
        binding.rowHiddenApps.setOnClickListener {
            if (prefs.isBiometricLockEnabled && prefs.isProUser) {
                val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                if (km?.isDeviceSecure == true) {
                    val intent = km.createConfirmDeviceCredentialIntent(
                        "Hidden Apps",
                        "Authenticate with fingerprint, face, or PIN"
                    )
                    if (intent != null) {
                        hiddenAppsAuthLauncher.launch(intent)
                        return@setOnClickListener
                    }
                }
            }
            startActivity(Intent(this, HiddenAppsActivity::class.java))
        }

        // Biometric Lock Toggle (Pro)
        binding.switchBiometricLock.setOnCheckedChangeListener { buttonView, isChecked ->
            if (isBindingUiState) return@setOnCheckedChangeListener
            if (isChecked && !prefs.isProUser) {
                buttonView.isChecked = false
                showProShowcaseDialog("Biometric Lock on Hidden Apps is a Shoki Pro feature.")
                return@setOnCheckedChangeListener
            }
            if (isChecked) {
                val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                if (km?.isDeviceSecure != true) {
                    buttonView.isChecked = false
                    Toast.makeText(this, "Please set a PIN, pattern, or fingerprint in Android Settings first", Toast.LENGTH_LONG).show()
                    return@setOnCheckedChangeListener
                }
            }
            prefs.isBiometricLockEnabled = isChecked
            updateUiState()
        }
        binding.rowBiometricLock.setOnClickListener {
            binding.switchBiometricLock.toggle()
        }

        // Mindful Delay Toggle (Pro)
        binding.switchMindfulDelay.setOnCheckedChangeListener { buttonView, isChecked ->
            if (isBindingUiState) return@setOnCheckedChangeListener
            if (isChecked && !prefs.isProUser) {
                buttonView.isChecked = false
                showProShowcaseDialog("Mindful Delay is a Shoki Pro feature.")
                return@setOnCheckedChangeListener
            }
            prefs.isMindfulDelayEnabled = isChecked
            updateUiState()
        }
        binding.rowMindfulDelay.setOnClickListener {
            binding.switchMindfulDelay.toggle()
        }

        // Mindful Delay Duration (Pro)
        binding.rowMindfulDuration.setOnClickListener {
            if (!prefs.isProUser) {
                showProShowcaseDialog("Custom pause duration is a Shoki Pro feature.")
                return@setOnClickListener
            }
            showMindfulDurationDialog()
        }

        // Manage Mindful Apps (Pro)
        binding.rowMindfulApps.setOnClickListener {
            if (!prefs.isProUser) {
                showProShowcaseDialog("Managing mindful apps is a Shoki Pro feature.")
                return@setOnClickListener
            }
            showMindfulAppsDialog()
        }

        // App Screen-Time Limits (Pro)
        binding.rowAppLimits.setOnClickListener {
            if (!prefs.isProUser) {
                showProShowcaseDialog("App Screen-Time Limits with gentle lockouts are a Shoki Pro feature.")
                return@setOnClickListener
            }
            ensureNotificationPermissionForLimits()
            if (!UsageHelper.hasUsagePermission(this)) {
                AppLimitDialogHelper.showUsageAccessPromptDialog(this)
            } else if (!UsageHelper.hasOverlayPermission(this)) {
                AppLimitDialogHelper.showOverlayPermissionPromptDialog(this) {
                    showAppLimitsManagerDialog()
                }
            } else {
                showAppLimitsManagerDialog()
            }
        }

        // Bottom Left Shortcut
        binding.rowShortcutBottomLeft.setOnClickListener {
            openShortcutPicker(isBottomLeft = true)
        }

        // Bottom Right Shortcut
        binding.rowShortcutBottomRight.setOnClickListener {
            openShortcutPicker(isBottomLeft = false)
        }

        // Swipe Left Shortcut
        binding.rowShortcutSwipeLeft.setOnClickListener {
            openSwipeShortcutPicker(isSwipeLeft = true)
        }

        // Swipe Right Shortcut
        binding.rowShortcutSwipeRight.setOnClickListener {
            openSwipeShortcutPicker(isSwipeLeft = false)
        }

        // Device & Battery Stability Help
        binding.rowStabilityHelp.setOnClickListener {
            showStabilityHelpDialog()
        }

        // Bug Report Form
        binding.rowReportBug.setOnClickListener {
            if (activeBugDialog?.isShowing == true) return@setOnClickListener
            activeBugDialog = BugReportHelper.showBugReportDialog(this, prefs.hideStatusBar) {
                activeBugDialog = null
            }
        }

        // Privacy Policy
        binding.rowPrivacyPolicy.setOnClickListener {
            openPrivacyPolicy()
        }
    }

    private fun openPrivacyPolicy() {
        val url = getString(R.string.privacy_policy_url)
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            val dialog = AlertDialog.Builder(this)
                .setTitle(R.string.pref_privacy_policy)
                .setMessage(
                    "Shoki has no INTERNET permission, no ads, and no analytics.\n\n" +
                        "Calendar, Usage Access, and Notification Listener data stay strictly on your device. " +
                        "Shoki Pro purchases are processed securely by Google Play Billing.\n\n" +
                        "Full policy: $url"
                )
                .setPositiveButton("OK", null)
                .create()
            InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
        }
    }

    private fun updateUiState() {
        isBindingUiState = true
        try {
            // Pro Status Badge
            if (prefs.isProUser) {
                binding.tvProBadge.text = "PRO"
                binding.tvProBadge.setBackgroundResource(R.drawable.bg_pro_badge)
                binding.tvProSubtitle.text = "All Pro features unlocked"
            } else {
                binding.tvProBadge.text = "FREE"
                binding.tvProBadge.setBackgroundColor(Color.parseColor("#444444"))
                binding.tvProSubtitle.text = "Widgets, Mindful Delay, Screen Limits, Auto-Launch, Pro Themes & Biometrics"
            }

            binding.tvHomeSlotsSummary.text = getString(R.string.pref_home_slots_count_summary, prefs.homeSlotsCount)
            binding.tvDefaultLauncherSummary.text = if (HomeRoleHelper.isDefaultHome(this)) {
                "Active — Shoki is your default home screen"
            } else {
                "Not set as default — Tap to switch"
            }
            binding.tvAppVersionFooter.text = "Shoki v${BugReportHelper.getAppVersionName(this)}"

            binding.tvThemeSummary.text = if (!prefs.isProUser) {
                getString(R.string.pref_theme_dark)
            } else {
                when (prefs.theme) {
                    Prefs.THEME_LIGHT -> "Light (Clean White) (Pro)"
                    Prefs.THEME_SYSTEM -> "System default (Pro)"
                    Prefs.THEME_SEPIA -> "Warm Paper (Sepia / E-Ink) (Pro)"
                    Prefs.THEME_FOREST -> "Forest Night (Botanical Dark) (Pro)"
                    Prefs.THEME_CHARCOAL -> "Charcoal Slate (Pro)"
                    Prefs.THEME_CYBER -> "Cyberpunk Midnight (Pro)"
                    else -> getString(R.string.pref_theme_dark)
                }
            }

            binding.tvTextSizeSummary.text = when (prefs.textSize) {
                Prefs.TEXT_SIZE_SMALL -> getString(R.string.pref_text_size_small)
                Prefs.TEXT_SIZE_LARGE -> getString(R.string.pref_text_size_large)
                else -> getString(R.string.pref_text_size_medium)
            }

            binding.tvAppAlignmentSummary.text = when (prefs.appAlignment) {
                Prefs.ALIGNMENT_CENTER -> "Center"
                Prefs.ALIGNMENT_RIGHT -> "Right"
                else -> "Left (Default)"
            }
            binding.switchHideStatusBar.isChecked = prefs.hideStatusBar

            binding.tvSearchBarPositionSummary.text = if (prefs.searchBarPosition == Prefs.SEARCH_POSITION_TOP) {
                getString(R.string.pref_search_bar_top)
            } else {
                getString(R.string.pref_search_bar_bottom)
            }

            binding.switchAutoKeyboard.isChecked = prefs.autoOpenKeyboard
            binding.switchAutoLaunch.isChecked = prefs.isProUser && prefs.autoLaunchSingleResult
            binding.tvHiddenAppsSummary.text = getString(R.string.pref_manage_hidden_summary, prefs.hiddenPackages.size)

            // Widgets state (Pro)
            binding.switchCalendarWidget.isChecked = prefs.isProUser && prefs.showCalendarWidget
            binding.switchDuolingoWidget.isChecked = prefs.isProUser && prefs.showDuolingoWidget
            val statusText = if (prefs.isDuolingoPracticedToday) "Practiced today (Streak safe)" else "Streak at risk (Not practiced today)"
            binding.tvDuolingoStreakSummary.text = "${prefs.duolingoStreak} days • $statusText"
            binding.switchDailyIntent.isChecked = prefs.showDailyIntent
            binding.switchScreenTimeGlance.isChecked = prefs.showScreenTimeGlance

            // Digital Detox (Pro) state
            binding.switchMindfulDelay.isChecked = prefs.isProUser && prefs.isMindfulDelayEnabled
            binding.tvMindfulDurationSummary.text = "${prefs.mindfulDelaySeconds} seconds"
            val installedApps = appRepo.getCachedApps()
            if (installedApps.isNotEmpty()) {
                val installedPackageNames = installedApps.map { it.packageName }.toSet()
                val validMindful = prefs.mindfulPackages.filter { installedPackageNames.contains(it) }.toSet()
                if (validMindful != prefs.mindfulPackages) {
                    prefs.mindfulPackages = validMindful
                }
            }
            val mindfulCount = prefs.mindfulPackages.size
            binding.tvMindfulAppsSummary.text = if (mindfulCount == 1) {
                "1 app configured with pause"
            } else {
                "$mindfulCount apps configured with pause"
            }
            val configuredLimitsCount = prefs.getAllConfiguredLimits().size
            binding.tvAppLimitsSummary.text = when {
                configuredLimitsCount > 0 && !UsageHelper.hasUsagePermission(this) ->
                    "$configuredLimitsCount apps capped (Usage Access needed)"
                configuredLimitsCount > 0 && !UsageHelper.hasOverlayPermission(this) ->
                    "$configuredLimitsCount apps capped (Tap to allow Overlay Guard)"
                configuredLimitsCount > 0 ->
                    "$configuredLimitsCount apps with daily caps (Guard active)"
                else ->
                    "In-app daily usage caps with automatic closing"
            }
            binding.switchBiometricLock.isChecked = prefs.isProUser && prefs.isBiometricLockEnabled

            // Shortcuts
            val leftKey = prefs.shortcutBottomLeft
            binding.tvShortcutBottomLeft.text = if (leftKey == Prefs.SPECIAL_SHORTCUT_PHONE) {
                getString(R.string.default_phone_name)
            } else {
                appRepo.findApp(leftKey)?.label ?: getString(R.string.default_phone_name)
            }

            val rightKey = prefs.shortcutBottomRight
            binding.tvShortcutBottomRight.text = if (rightKey == Prefs.SPECIAL_SHORTCUT_CAMERA) {
                getString(R.string.default_camera_name)
            } else {
                appRepo.findApp(rightKey)?.label ?: getString(R.string.default_camera_name)
            }

            val swipeLeftKey = prefs.shortcutSwipeLeft
            binding.tvShortcutSwipeLeft.text = if (swipeLeftKey.isNullOrBlank()) {
                getString(R.string.none_assigned)
            } else {
                appRepo.findApp(swipeLeftKey)?.label ?: getString(R.string.none_assigned)
            }

            val swipeRightKey = prefs.shortcutSwipeRight
            binding.tvShortcutSwipeRight.text = if (swipeRightKey.isNullOrBlank()) {
                getString(R.string.none_assigned)
            } else {
                appRepo.findApp(swipeRightKey)?.label ?: getString(R.string.none_assigned)
            }
        } finally {
            isBindingUiState = false
        }
    }

    private fun ensureNotificationPermissionForLimits() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun openDefaultLauncherSettings() {
        if (HomeRoleHelper.isDefaultHome(this)) {
            HomeRoleHelper.openSystemHomeSettings(this)
            return
        }
        defaultHomeRequestSentAt = SystemClock.elapsedRealtime()
        if (!HomeRoleHelper.requestDefaultHome(this, defaultHomeRoleLauncher)) {
            defaultHomeRequestSentAt = 0L
        }
    }

    private fun showSlotsCountDialog() {
        val options = (0..10).map { count ->
            if (count > 6) "$count apps (Pro)" else "$count apps"
        }.toTypedArray()
        val currentIndex = prefs.homeSlotsCount.coerceIn(0, 10)

        AlertDialog.Builder(this)
            .setTitle(R.string.pref_home_slots_count)
            .setSingleChoiceItems(options, currentIndex) { dialog, which ->
                if (which > 6 && !prefs.isProUser) {
                    dialog.dismiss()
                    showProShowcaseDialog("Pinning up to 10 apps on your home screen is a Shoki Pro feature.")
                    return@setSingleChoiceItems
                }
                prefs.homeSlotsCount = which
                updateUiState()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .create().also { InsetsUtils.showDialogPreservingStatusBar(it, prefs.hideStatusBar) }
    }

    private fun showThemeDialog() {
        val options = arrayOf(
            getString(R.string.pref_theme_dark) + " (Free)",
            "Light (Clean White) (Pro)",
            "System default (Pro)",
            "Warm Paper (Sepia / E-Ink) (Pro)",
            "Forest Night (Botanical Dark) (Pro)",
            "Charcoal Slate (Soft Slate) (Pro)",
            "Cyberpunk Midnight (Neon Cyan) (Pro)"
        )
        val currentIndex = if (!prefs.isProUser) 0 else when (prefs.theme) {
            Prefs.THEME_LIGHT -> 1
            Prefs.THEME_SYSTEM -> 2
            Prefs.THEME_SEPIA -> 3
            Prefs.THEME_FOREST -> 4
            Prefs.THEME_CHARCOAL -> 5
            Prefs.THEME_CYBER -> 6
            else -> 0
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.pref_theme)
            .setSingleChoiceItems(options, currentIndex) { dialog, which ->
                if (which != 0 && !prefs.isProUser) {
                    dialog.dismiss()
                    showProShowcaseDialog("Dark AMOLED is the free theme. Light mode, System default, and aesthetic themes are part of Shoki Pro.")
                    return@setSingleChoiceItems
                }
                val newTheme = when (which) {
                    1 -> Prefs.THEME_LIGHT
                    2 -> Prefs.THEME_SYSTEM
                    3 -> Prefs.THEME_SEPIA
                    4 -> Prefs.THEME_FOREST
                    5 -> Prefs.THEME_CHARCOAL
                    6 -> Prefs.THEME_CYBER
                    else -> Prefs.THEME_DARK
                }
                prefs.theme = newTheme
                when (newTheme) {
                    Prefs.THEME_LIGHT -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
                    Prefs.THEME_SYSTEM -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
                    else -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
                }
                updateUiState()
                dialog.dismiss()
                recreate()
            }
            .setNegativeButton(R.string.cancel, null)
            .create().also { InsetsUtils.showDialogPreservingStatusBar(it, prefs.hideStatusBar) }
    }

    private fun showMindfulDurationDialog() {
        val durations = intArrayOf(3, 5, 10, 15)
        val options = arrayOf(
            "3 seconds (Quick reflection)",
            "5 seconds (Recommended)",
            "10 seconds (Deep pause)",
            "15 seconds (Intense detox)"
        )
        val currentIdx = durations.indexOf(prefs.mindfulDelaySeconds).let { if (it >= 0) it else 1 }

        AlertDialog.Builder(this)
            .setTitle("Pause Duration")
            .setSingleChoiceItems(options, currentIdx) { dialog, which ->
                prefs.mindfulDelaySeconds = durations[which]
                updateUiState()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .create().also { InsetsUtils.showDialogPreservingStatusBar(it, prefs.hideStatusBar) }
    }

    private fun showMindfulAppsDialog() {
        val allApps = appRepo.getCachedApps().sortedBy { it.label.lowercase() }
        val installedPackageNames = allApps.map { it.packageName }.toSet()
        // Prune any stale or uninstalled packages
        val validCurrent = prefs.mindfulPackages.filter { installedPackageNames.contains(it) }.toSet()
        if (validCurrent != prefs.mindfulPackages) {
            prefs.mindfulPackages = validCurrent
        }

        val labels = allApps.map { it.label }.toTypedArray()
        val checked = allApps.map { validCurrent.contains(it.packageName) }.toBooleanArray()

        AlertDialog.Builder(this)
            .setTitle("Select Mindful Apps")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val app = allApps[which]
                val current = prefs.mindfulPackages.toMutableSet()
                if (isChecked) {
                    current.add(app.packageName)
                } else {
                    current.remove(app.packageName)
                }
                prefs.mindfulPackages = current
            }
            .setPositiveButton("Done") { _, _ ->
                updateUiState()
            }
            .create().also { InsetsUtils.showDialogPreservingStatusBar(it, prefs.hideStatusBar) }
    }

    private fun showProShowcaseDialog(reason: String? = null) {
        if (activeProDialog?.isShowing == true) return

        val dialog = Dialog(this)
        val dialogBinding = DialogShokiProBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

        val billing = BillingManager.getInstance(this)

        fun updateUi() {
            val isPro = prefs.isProUser
            if (isPro) {
                dialogBinding.tvDialogProBadge.text = "PRO"
                dialogBinding.tvDialogProBadge.setBackgroundResource(R.drawable.bg_pro_badge)
                dialogBinding.layoutProActive.visibility = View.VISIBLE
                dialogBinding.layoutPlans.visibility = View.GONE
            } else {
                dialogBinding.tvDialogProBadge.text = "FREE"
                dialogBinding.tvDialogProBadge.setBackgroundColor(Color.parseColor("#444444"))
                dialogBinding.layoutProActive.visibility = View.GONE
                dialogBinding.layoutPlans.visibility = View.VISIBLE
            }

            val prices = billing.getFormattedPrices()
            prices[BillingManager.PRODUCT_YEARLY]?.let { dialogBinding.tvPriceYearly.text = it }
            prices[BillingManager.PRODUCT_MONTHLY]?.let { dialogBinding.tvPriceMonthly.text = it }
            prices[BillingManager.PRODUCT_LIFETIME]?.let { dialogBinding.tvPriceLifetime.text = it }
        }

        updateUi()

        billing.setCallback(object : BillingManager.BillingCallback {
            override fun onProductsLoaded(prices: Map<String, String>) {
                updateUi()
            }

            override fun onPurchaseSuccess() {
                updateUi()
                updateUiState()
                Toast.makeText(this@SettingsActivity, "Welcome to Shoki Pro", Toast.LENGTH_LONG).show()
            }

            override fun onPurchaseFailed(errorMessage: String) {
                Toast.makeText(this@SettingsActivity, errorMessage, Toast.LENGTH_SHORT).show()
            }
        })

        if (!reason.isNullOrBlank()) {
            Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
        }

        dialogBinding.btnPlanYearly.setOnClickListener {
            billing.launchBillingFlow(this, BillingManager.PRODUCT_YEARLY)
        }

        dialogBinding.btnPlanMonthly.setOnClickListener {
            billing.launchBillingFlow(this, BillingManager.PRODUCT_MONTHLY)
        }

        dialogBinding.btnPlanLifetime.setOnClickListener {
            billing.launchBillingFlow(this, BillingManager.PRODUCT_LIFETIME)
        }

        dialogBinding.btnRestorePurchases.setOnClickListener {
            Toast.makeText(this, "Checking Google Play for previous purchases…", Toast.LENGTH_SHORT).show()
            billing.queryActivePurchases { isPro ->
                updateUi()
                updateUiState()
                if (isPro) {
                    Toast.makeText(this, "Pro purchase restored", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "No active subscription found for this Google account.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        dialog.setOnDismissListener {
            billing.setCallback(null)
            if (activeProDialog == dialog) {
                activeProDialog = null
            }
        }

        dialogBinding.btnCloseProDialog.setOnClickListener {
            dialog.dismiss()
        }

        activeProDialog = dialog
        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
    }

    private fun showAppLimitsManagerDialog() {
        val dialog = Dialog(this, android.R.style.Theme_NoTitleBar)
        val pickerBinding = DialogAppPickerBinding.inflate(layoutInflater)
        dialog.setContentView(pickerBinding.root)

        pickerBinding.tvPickerTitle.text = "App Screen-Time Limits"
        pickerBinding.btnClearOption.isVisible = false

        val pickerAdapter = AppListAdapter(
            onAppClick = { chosenApp ->
                AppLimitDialogHelper.showSetAppLimitDialog(this, chosenApp) {
                    updateUiState()
                    dialog.dismiss()
                }
            }
        )

        pickerBinding.rvPickerApps.apply {
            layoutManager = LinearLayoutManager(this@SettingsActivity)
            adapter = pickerAdapter
            setHasFixedSize(true)
        }

        val allApps = appRepo.getCachedApps()
            .filterNot { prefs.isAppHidden(it.componentKey) || it.packageName == packageName }
            .sortedWith(compareByDescending<AppModel> { prefs.getAppScreenTimeLimit(it.packageName) > 0 }.thenBy { it.label.lowercase() })
        pickerAdapter.submitList(allApps)

        pickerBinding.etPickerSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                pickerAdapter.filter(s?.toString().orEmpty())
            }
        })

        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
    }

    private fun showTextSizeDialog() {
        val options = arrayOf(
            getString(R.string.pref_text_size_small),
            getString(R.string.pref_text_size_medium),
            getString(R.string.pref_text_size_large)
        )
        val currentIndex = when (prefs.textSize) {
            Prefs.TEXT_SIZE_SMALL -> 0
            Prefs.TEXT_SIZE_LARGE -> 2
            else -> 1
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.pref_text_size)
            .setSingleChoiceItems(options, currentIndex) { dialog, which ->
                val newSize = when (which) {
                    0 -> Prefs.TEXT_SIZE_SMALL
                    2 -> Prefs.TEXT_SIZE_LARGE
                    else -> Prefs.TEXT_SIZE_MEDIUM
                }
                prefs.textSize = newSize
                updateUiState()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .create().also { InsetsUtils.showDialogPreservingStatusBar(it, prefs.hideStatusBar) }
    }

    private fun showAppAlignmentDialog() {
        val options = arrayOf(
            "Left (Default)",
            "Center",
            "Right"
        )
        val currentIndex = when (prefs.appAlignment) {
            Prefs.ALIGNMENT_CENTER -> 1
            Prefs.ALIGNMENT_RIGHT -> 2
            else -> 0
        }

        AlertDialog.Builder(this)
            .setTitle("Text Alignment")
            .setSingleChoiceItems(options, currentIndex) { dialog, which ->
                val newAlignment = when (which) {
                    1 -> Prefs.ALIGNMENT_CENTER
                    2 -> Prefs.ALIGNMENT_RIGHT
                    else -> Prefs.ALIGNMENT_LEFT
                }
                prefs.appAlignment = newAlignment
                updateUiState()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .create().also { InsetsUtils.showDialogPreservingStatusBar(it, prefs.hideStatusBar) }
    }

    private fun showSearchBarPositionDialog() {
        val options = arrayOf(
            getString(R.string.pref_search_bar_bottom),
            getString(R.string.pref_search_bar_top)
        )
        val currentIndex = if (prefs.searchBarPosition == Prefs.SEARCH_POSITION_TOP) 1 else 0

        AlertDialog.Builder(this)
            .setTitle(R.string.pref_search_bar_position)
            .setSingleChoiceItems(options, currentIndex) { dialog, which ->
                prefs.searchBarPosition = if (which == 1) {
                    Prefs.SEARCH_POSITION_TOP
                } else {
                    Prefs.SEARCH_POSITION_BOTTOM
                }
                updateUiState()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .create().also { InsetsUtils.showDialogPreservingStatusBar(it, prefs.hideStatusBar) }
    }

    private fun showDuolingoEditDialog() {
        val dialog = Dialog(this)
        val dialogBinding = DialogDuolingoEditBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

        val currentStreak = prefs.duolingoStreak
        if (currentStreak > 0) {
            dialogBinding.etStreakCount.setText(currentStreak.toString())
            dialogBinding.etStreakCount.setSelection(dialogBinding.etStreakCount.text.length)
        } else {
            dialogBinding.etStreakCount.setText("")
        }
        dialogBinding.switchPracticedToday.isChecked = prefs.isDuolingoPracticedToday

        dialogBinding.rowPracticedToday.setOnClickListener {
            dialogBinding.switchPracticedToday.toggle()
        }

        dialogBinding.rowAutoSyncAccess.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            } catch (e: Exception) {
                Toast.makeText(this, "Could not open Notification Access settings", Toast.LENGTH_SHORT).show()
            }
        }

        dialogBinding.btnOpenDuolingoApp.setOnClickListener {
            dialog.dismiss()
            val launchIntent = packageManager.getLaunchIntentForPackage("com.duolingo")
            if (launchIntent != null) {
                startActivity(launchIntent)
            } else {
                Toast.makeText(this, R.string.duolingo_not_installed, Toast.LENGTH_SHORT).show()
            }
        }

        dialogBinding.btnCancelDuolingo.setOnClickListener {
            dialog.dismiss()
        }

        dialogBinding.btnSaveDuolingo.setOnClickListener {
            val count = dialogBinding.etStreakCount.text.toString().toIntOrNull() ?: prefs.duolingoStreak
            prefs.duolingoStreak = count
            prefs.isDuolingoPracticedToday = dialogBinding.switchPracticedToday.isChecked
            updateUiState()
            dialog.dismiss()
        }

        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
    }

    private fun openShortcutPicker(isBottomLeft: Boolean) {
        val dialog = Dialog(this, android.R.style.Theme_NoTitleBar)
        val pickerBinding = DialogAppPickerBinding.inflate(layoutInflater)
        dialog.setContentView(pickerBinding.root)

        pickerBinding.tvPickerTitle.text = if (isBottomLeft) {
            getString(R.string.pref_shortcut_bottom_left)
        } else {
            getString(R.string.pref_shortcut_bottom_right)
        }

        pickerBinding.btnClearOption.text = getString(R.string.reset_default)
        pickerBinding.btnClearOption.setOnClickListener {
            if (isBottomLeft) {
                prefs.shortcutBottomLeft = Prefs.SPECIAL_SHORTCUT_PHONE
            } else {
                prefs.shortcutBottomRight = Prefs.SPECIAL_SHORTCUT_CAMERA
            }
            updateUiState()
            dialog.dismiss()
        }

        val pickerAdapter = AppListAdapter(
            onAppClick = { chosenApp ->
                if (isBottomLeft) {
                    prefs.shortcutBottomLeft = chosenApp.componentKey
                } else {
                    prefs.shortcutBottomRight = chosenApp.componentKey
                }
                updateUiState()
                dialog.dismiss()
            }
        )

        pickerBinding.rvPickerApps.apply {
            layoutManager = LinearLayoutManager(this@SettingsActivity)
            adapter = pickerAdapter
            setHasFixedSize(true)
        }

        val allApps = appRepo.getCachedApps().filterNot { prefs.isAppHidden(it.componentKey) }
        pickerAdapter.submitList(allApps)

        pickerBinding.etPickerSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                pickerAdapter.filter(s?.toString().orEmpty())
            }
        })

        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
    }

    private fun openSwipeShortcutPicker(isSwipeLeft: Boolean) {
        val dialog = Dialog(this, android.R.style.Theme_NoTitleBar)
        val pickerBinding = DialogAppPickerBinding.inflate(layoutInflater)
        dialog.setContentView(pickerBinding.root)

        pickerBinding.tvPickerTitle.text = if (isSwipeLeft) {
            getString(R.string.pref_shortcut_swipe_left)
        } else {
            getString(R.string.pref_shortcut_swipe_right)
        }

        pickerBinding.btnClearOption.text = getString(R.string.none_assigned)
        pickerBinding.btnClearOption.setOnClickListener {
            if (isSwipeLeft) {
                prefs.shortcutSwipeLeft = null
            } else {
                prefs.shortcutSwipeRight = null
            }
            updateUiState()
            dialog.dismiss()
        }

        val pickerAdapter = AppListAdapter(
            onAppClick = { chosenApp ->
                if (isSwipeLeft) {
                    prefs.shortcutSwipeLeft = chosenApp.componentKey
                } else {
                    prefs.shortcutSwipeRight = chosenApp.componentKey
                }
                updateUiState()
                dialog.dismiss()
            }
        )

        pickerBinding.rvPickerApps.apply {
            layoutManager = LinearLayoutManager(this@SettingsActivity)
            adapter = pickerAdapter
            setHasFixedSize(true)
        }

        val allApps = appRepo.getCachedApps().filterNot { prefs.isAppHidden(it.componentKey) }
        pickerAdapter.submitList(allApps)

        pickerBinding.etPickerSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                pickerAdapter.filter(s?.toString().orEmpty())
            }
        })

        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
    }

    /**
     * Multi-OEM Device & Battery Stability Guide Dialog.
     * Helps users across Samsung, Xiaomi, Oppo, Realme, OnePlus, Vivo, Honor, and Pixel
     * keep Shoki running reliably in the background and set as the default home app.
     */
    private fun showStabilityHelpDialog() {
        val message = """
            Tips to keep Shoki active and set as your home screen across Android devices:

            1. Allow Unrestricted Battery Usage:
            Open Settings -> Apps -> Shoki -> Battery and choose Unrestricted / Don't optimize so daily limits and shortcuts stay active.

            2. Allow Background / Autostart (Xiaomi, Oppo, Realme, OnePlus, Vivo, Honor):
            On devices with background managers, enable Autostart / Background activity for Shoki and lock Shoki in Recents if needed.

            3. Set as Default Home App:
            Open Settings -> Apps -> Default apps -> Home app and choose Shoki.
        """.trimIndent()

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.pref_stability_help)
            .setMessage(message)
            .setPositiveButton("Open Battery Settings") { _, _ ->
                tryOpenBatterySettings()
            }
            .setNegativeButton("Close", null)
            .create()
        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
    }

    private fun tryOpenBatterySettings() {
        val manufacturer = android.os.Build.MANUFACTURER.lowercase(java.util.Locale.ROOT)
        val oemIntents = mutableListOf<Intent>()

        when {
            manufacturer.contains("xiaomi") || manufacturer.contains("redmi") || manufacturer.contains("poco") -> {
                oemIntents.add(Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")))
                oemIntents.add(
                    Intent().setComponent(ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"))
                        .putExtra("package_name", packageName)
                        .putExtra("package_label", getString(R.string.app_name))
                )
            }
            manufacturer.contains("oppo") || manufacturer.contains("realme") || manufacturer.contains("oneplus") -> {
                oemIntents.add(Intent().setComponent(ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity")))
                oemIntents.add(Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")))
                oemIntents.add(Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity")))
                oemIntents.add(Intent().setComponent(ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity")))
            }
            manufacturer.contains("vivo") || manufacturer.contains("iqoo") -> {
                oemIntents.add(Intent().setComponent(ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")))
                oemIntents.add(Intent().setComponent(ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.PurviewTabActivity")))
                oemIntents.add(Intent().setComponent(ComponentName("com.iqoo.secure", "com.iqoo.secure.MainGuideActivity")))
            }
            manufacturer.contains("samsung") -> {
                oemIntents.add(Intent().setComponent(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")))
                oemIntents.add(Intent().setComponent(ComponentName("com.samsung.android.sm", "com.samsung.android.sm.battery.ui.BatteryActivity")))
            }
            manufacturer.contains("huawei") || manufacturer.contains("honor") -> {
                oemIntents.add(Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")))
                oemIntents.add(Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity")))
            }
        }

        // Standard Android fallbacks: App Details -> Battery Optimization list
        oemIntents.add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        })
        oemIntents.add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))

        for (intent in oemIntents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
                return
            } catch (e: Exception) {
                // Try next intent
            }
        }

        Toast.makeText(this, "Could not open system settings", Toast.LENGTH_SHORT).show()
    }

    private fun vibrateTick() {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? android.os.VibratorManager
                vibratorManager?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(android.os.VibrationEffect.createOneShot(20, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(20)
            }
        } catch (e: Exception) {
            // Ignored
        }
    }
}
