package com.shoki.launcher

import android.Manifest
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.shoki.launcher.billing.BillingManager
import com.shoki.launcher.data.AppModel
import com.shoki.launcher.data.AppRepository
import com.shoki.launcher.data.CalendarEventModel
import com.shoki.launcher.data.CalendarRepository
import com.shoki.launcher.data.DailyFocusItem
import com.shoki.launcher.data.UsageHelper
import android.os.CountDownTimer
import com.shoki.launcher.data.Prefs
import com.shoki.launcher.databinding.ActivityMainBinding
import com.shoki.launcher.databinding.DialogAppActionsBinding
import com.shoki.launcher.databinding.DialogAppPickerBinding
import com.shoki.launcher.databinding.DialogDailyIntentBinding
import com.shoki.launcher.databinding.DialogDuolingoEditBinding
import com.shoki.launcher.databinding.DialogGentleLockoutBinding
import com.shoki.launcher.databinding.DialogShokiProBinding
import com.shoki.launcher.databinding.DialogMindfulDelayBinding
import com.shoki.launcher.databinding.DialogRenameBinding
import com.shoki.launcher.databinding.ItemCalendarEventBinding
import com.shoki.launcher.databinding.ItemDailyFocusBinding
import com.shoki.launcher.databinding.ItemHomeSlotBinding
import com.shoki.launcher.service.AppLimitMonitorService
import com.shoki.launcher.service.DuolingoNotificationListener
import com.shoki.launcher.ui.AppLimitDialogHelper
import com.shoki.launcher.ui.AppListAdapter
import com.shoki.launcher.ui.GestureHandler
import com.shoki.launcher.ui.HomeRoleHelper
import com.shoki.launcher.ui.InAppUpdateHelper
import com.shoki.launcher.ui.InsetsUtils
import com.shoki.launcher.ui.ScreenUtils
import com.shoki.launcher.ui.ThemeUtils
import com.shoki.launcher.ui.WidgetShelfController
import java.lang.reflect.Method

/**
 * Main Home Launcher Activity.
 *
 * Implements strict lightweight launcher standards:
 * - launchMode="singleTask" handling home button presses.
 * - Non-destructive back button handling (closes drawer or ignores).
 * - Zero heavy libraries, zero Jetpack Compose overhead, zero image icon decoding.
 * - Full edge-to-edge support for vivo Y53s notch and gesture pill.
 */
class MainActivity : AppCompatActivity(), AppRepository.OnAppsChangedListener {

    companion object {
        const val EXTRA_LOCKOUT_PACKAGE = "extra_lockout_package"
        const val EXTRA_LOCKOUT_USED_MINUTES = "extra_lockout_used_minutes"
        const val EXTRA_LOCKOUT_LIMIT_MINUTES = "extra_lockout_limit_minutes"
        const val EXTRA_DEMO_UPDATE = "extra_demo_update"

        @Volatile
        var isForeground: Boolean = false
            private set
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: Prefs
    private lateinit var appRepo: AppRepository
    private lateinit var drawerAdapter: AppListAdapter
    private lateinit var drawerLayoutManager: LinearLayoutManager

    private var activeDialog: Dialog? = null
    private var duolingoLaunchTime: Long = 0L
    private var lastCalendarQueryTime: Long = 0L
    private var calendarObserver: android.database.ContentObserver? = null

    private enum class DragMode {
        NONE,
        OPEN_DRAWER,
        CLOSE_DRAWER,
        OPEN_WIDGETS,
        CLOSE_WIDGETS
    }

    private var touchStartX = 0f
    private var touchStartY = 0f
    private var isInterceptingSwipe = false
    private var dragMode = DragMode.NONE
    private var widgetSlideSign = -1f // -1f = enters from left edge, +1f = enters from right edge
    private var velocityTracker: VelocityTracker? = null
    private val smoothInterpolator = FastOutSlowInInterpolator()
    private var gestureHandler: GestureHandler? = null
    private lateinit var widgetShelfController: WidgetShelfController
    private var inAppUpdateHelper: InAppUpdateHelper? = null

    // UI state trackers to prevent unnecessary layout passes and IPC churn on gesture transitions
    private var lastAppliedSlotCount: Int = -1
    private var lastAppliedTextSize: String? = null
    private var lastAppliedAlignment: String? = null
    private var lastAppliedSearchPosition: String? = null
    private var lastAppliedShowDuolingo: Boolean? = null
    private var lastAppliedDuolingoStreak: Int = -1
    private var lastAppliedDuolingoPracticed: Boolean? = null
    private var lastAppliedShowCalendar: Boolean? = null
    private var lastAppliedIsPro: Boolean? = null
    private var lastAppliedHiddenPackagesHash: Int = -1
    private var lastAppliedShowDailyIntent: Boolean? = null
    private var lastAppliedDailyIntentText: String? = null
    private var lastAppliedDailyIntentCompleted: Boolean? = null
    private var lastAppliedDailyFocusHash: Int = -1
    private var lastAppliedShowScreenTime: Boolean? = null
    private var lastScreenTimeQueryTime: Long = 0L

    private var needsAppsRefreshOnResume = false
    private var needsDailyRefreshOnResume = false
    private var isLaunchingApp = false
    private var deferredResumeRunnable: Runnable? = null
    private var lastFittedAvailableHeight = -1
    private var lastFittedSlotCount = -1
    private var lastFittedTextSize: String? = null
    private var slotsNeedResize = true
    private var defaultHomeRequestSentAt = 0L
    private var hasCheckedPostNotifications = false

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            AppLimitMonitorService.syncMonitoringState(this)
        }
    }

    private val widgetBindLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (::widgetShelfController.isInitialized) {
            widgetShelfController.handleBindResult(result.resultCode)
        }
    }

    private val defaultHomeRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (HomeRoleHelper.isDefaultHome(this)) {
            HomeRoleHelper.launchHomeTask(this)
            Toast.makeText(this, "Shoki set as default launcher", Toast.LENGTH_SHORT).show()
        } else {
            val elapsed = SystemClock.elapsedRealtime() - defaultHomeRequestSentAt
            if (defaultHomeRequestSentAt > 0L && elapsed < 250L) {
                HomeRoleHelper.openSystemHomeSettings(this)
            }
        }
        defaultHomeRequestSentAt = 0L
    }

    private val timeDateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action
            val dateChanged = action == Intent.ACTION_DATE_CHANGED || action == Intent.ACTION_TIMEZONE_CHANGED
            if (!isForeground) {
                needsDailyRefreshOnResume = true
                return
            }
            loadTodayCalendarEvents(force = true)
            renderScreenTimeGlance(force = true)
            if (dateChanged) {
                renderDailyIntent()
            }
        }
    }

    private val duolingoReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            renderDuolingoWidget()
        }
    }

    private val calendarPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            registerCalendarObserver()
            loadTodayCalendarEvents(force = true)
        } else {
            Toast.makeText(this, R.string.calendar_permission_denied, Toast.LENGTH_SHORT).show()
        }
    }

    private val onBackPressedCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (activeDialog?.isShowing == true) {
                activeDialog?.dismiss()
                activeDialog = null
                return
            }
            if (binding.drawerContainer.isVisible) {
                closeDrawer()
                return
            }
            if (binding.widgetsContainer.isVisible) {
                closeWidgetsSection()
                return
            }
            // Intentionally consume back press on home screen without finishing activity
        }
    }

    private var currentAppliedTheme: String = ""
    private var lastOrientation: Int = Configuration.ORIENTATION_UNDEFINED
    private var lastNightModeMask: Int = Configuration.UI_MODE_NIGHT_UNDEFINED
    private var lastScreenWidthDp: Int = Configuration.SCREEN_WIDTH_DP_UNDEFINED
    private var lastScreenHeightDp: Int = Configuration.SCREEN_HEIGHT_DP_UNDEFINED
    private var lastSmallestScreenWidthDp: Int = Configuration.SMALLEST_SCREEN_WIDTH_DP_UNDEFINED

    private fun applyCustomTheme() {
        setTheme(ThemeUtils.resolveThemeResId(this, prefs))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ScreenUtils.applyOrientationPolicy(this)
        lastOrientation = resources.configuration.orientation
        lastNightModeMask = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        lastScreenWidthDp = resources.configuration.screenWidthDp
        lastScreenHeightDp = resources.configuration.screenHeightDp
        lastSmallestScreenWidthDp = resources.configuration.smallestScreenWidthDp
        prefs = Prefs.getInstance(this)
        currentAppliedTheme = prefs.theme
        applyCustomTheme()
        super.onCreate(savedInstanceState)

        // Edge-to-edge window setup
        WindowCompat.setDecorFitsSystemWindows(window, false)

        appRepo = AppRepository.getInstance(this)
        // Connect to AppRepository once per Activity lifetime; delivers cached apps immediately
        appRepo.onStart(this)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        onBackPressedDispatcher.addCallback(this, onBackPressedCallback)

        setupInsets()
        setupWidgetsSection()
        inAppUpdateHelper = InAppUpdateHelper(
            activity = this,
            prefs = prefs,
            canShowDialog = {
                isForeground &&
                    !isFinishing &&
                    !isDestroyed &&
                    activeDialog?.isShowing != true &&
                    !binding.drawerContainer.isVisible &&
                    !binding.widgetsContainer.isVisible
            },
            onDialogChanged = { dialog -> activeDialog = dialog }
        )
        setupHomeLayoutAutoFit()
        applyResponsiveHomeLayout()
        val bgColor = getThemeColor(R.attr.launcherBackground)
        window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        window.setBackgroundDrawable(ColorDrawable(bgColor))
        binding.rootLayout.setBackgroundColor(bgColor)
        binding.homeContainer.background = null
        binding.drawerContainer.setBackgroundColor(bgColor)
        InsetsUtils.applyStatusBarBehavior(window, prefs.hideStatusBar, bgColor, force = true)
        InsetsUtils.attachStatusBarGuard(window) { prefs.hideStatusBar }
        setupRecyclerView()
        setupSearch()
        applySearchBarPosition()
        setupGestures()
        setupShortcuts()
        setupCalendarWidget()
        setupDuolingoWidget()
        setupDailyIntent()
        setupScreenTimeGlance()

        try {
            val filter = IntentFilter(DuolingoNotificationListener.ACTION_DUOLINGO_UPDATED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(duolingoReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(duolingoReceiver, filter)
            }
        } catch (e: Exception) {
            // Ignored
        }

        try {
            val timeFilter = IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }
            registerReceiver(timeDateReceiver, timeFilter)
        } catch (e: Exception) {
            // Ignored
        }

        handleLockoutIntent(intent)
        if (!prefs.hasCompletedTour) {
            maybeShowQuickTourOnFirstLaunch()
        } else {
            maybePromptDefaultHomeOnFirstLaunch()
        }
    }

    private fun isTwoPaneLandscape(): Boolean {
        return ScreenUtils.isTablet(this) &&
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    }

    private fun applyResponsiveHomeLayout() {
        val twoPane = isTwoPaneLandscape()
        val homePadH = resources.getDimensionPixelSize(R.dimen.home_padding_horizontal)
        val homePadTop = resources.getDimensionPixelSize(R.dimen.home_padding_top)
        val bottomPadBottom = resources.getDimensionPixelSize(R.dimen.home_bottom_padding_bottom)
        val drawerPadH = resources.getDimensionPixelSize(R.dimen.drawer_padding_horizontal)
        val density = resources.displayMetrics.density
        val pad12 = (12 * density).toInt()
        val pad16 = (16 * density).toInt()
        val pad24 = (24 * density).toInt()

        if (twoPane) {
            binding.homeContentRow.orientation = android.widget.LinearLayout.HORIZONTAL
            binding.clockArea.layoutParams = android.widget.LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.MATCH_PARENT,
                0.46f
            )
            binding.clockArea.gravity = Gravity.CENTER_VERTICAL
            binding.clockArea.setPadding(homePadH, pad16, pad24, pad16)

            binding.homeMiddleContainer.layoutParams = android.widget.LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.MATCH_PARENT,
                0.54f
            )
            binding.homeMiddleContainer.setPadding(0, 0, homePadH, 0)
        } else {
            binding.homeContentRow.orientation = android.widget.LinearLayout.VERTICAL
            binding.clockArea.layoutParams = android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            binding.clockArea.gravity = Gravity.TOP
            binding.clockArea.setPadding(
                homePadH,
                binding.clockArea.paddingTop.coerceAtLeast(homePadTop),
                homePadH,
                pad12
            )

            binding.homeMiddleContainer.layoutParams = android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            binding.homeMiddleContainer.setPadding(0, 0, 0, 0)
        }

        binding.clockTime.setTextSize(
            TypedValue.COMPLEX_UNIT_PX,
            resources.getDimension(R.dimen.clock_time_text_size)
        )
        binding.clockDate.setTextSize(
            TypedValue.COMPLEX_UNIT_PX,
            resources.getDimension(R.dimen.clock_date_text_size)
        )
        val shortcutSizePx = resources.getDimension(R.dimen.bottom_shortcut_text_size)
        binding.btnSettings.setTextSize(TypedValue.COMPLEX_UNIT_PX, shortcutSizePx)
        binding.bottomShortcutsContainer.setPadding(
            homePadH,
            pad16,
            homePadH,
            binding.bottomShortcutsContainer.paddingBottom.coerceAtLeast(bottomPadBottom)
        )

        binding.searchHeader.setPadding(
            drawerPadH,
            binding.searchHeader.paddingTop,
            drawerPadH,
            binding.searchHeader.paddingBottom
        )
        val drawerListPadH = if (ScreenUtils.isTablet(this)) drawerPadH else 0
        binding.rvAppDrawer.setPadding(
            drawerListPadH,
            binding.rvAppDrawer.paddingTop,
            drawerListPadH,
            binding.rvAppDrawer.paddingBottom
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val newNightMask = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (prefs.isProUser && prefs.theme == Prefs.THEME_SYSTEM && newNightMask != lastNightModeMask) {
            lastNightModeMask = newNightMask
            recreate()
            return
        }
        lastNightModeMask = newNightMask

        val layoutConfigChanged = newConfig.orientation != lastOrientation ||
            newConfig.screenWidthDp != lastScreenWidthDp ||
            newConfig.screenHeightDp != lastScreenHeightDp ||
            newConfig.smallestScreenWidthDp != lastSmallestScreenWidthDp

        // Ignore keyboard/navigation-only config changes (common on tablets during notification
        // RemoteInput replies or floating keyboard transitions) so we don't thrash layout or SystemUI.
        if (!layoutConfigChanged) {
            return
        }

        lastOrientation = newConfig.orientation
        lastScreenWidthDp = newConfig.screenWidthDp
        lastScreenHeightDp = newConfig.screenHeightDp
        lastSmallestScreenWidthDp = newConfig.smallestScreenWidthDp
        ScreenUtils.applyOrientationPolicy(this)
        applyResponsiveHomeLayout()

        val lm = drawerLayoutManager
        if (lm is GridLayoutManager) {
            val targetSpan = resources.getInteger(R.integer.drawer_span_count).coerceAtLeast(1)
            if (lm.spanCount != targetSpan) {
                lm.spanCount = targetSpan
            }
        }
        slotsNeedResize = true
        applySlotSizing()
        if (binding.widgetsContainer.isVisible && ::widgetShelfController.isInitialized) {
            widgetShelfController.renderWidgets()
        }
        ViewCompat.requestApplyInsets(binding.rootLayout)
        if (hasWindowFocus()) {
            InsetsUtils.applyStatusBarBehavior(
                window,
                prefs.hideStatusBar,
                getThemeColor(R.attr.launcherBackground),
                force = true
            )
        }
    }

    private fun maybeShowQuickTourOnFirstLaunch() {
        if (prefs.hasCompletedTour) return
        binding.rootLayout.post {
            if (isFinishing || isDestroyed || activeDialog?.isShowing == true) return@post
            showQuickTourStep(0)
        }
    }

    private fun showQuickTourStep(step: Int) {
        val steps = listOf(
            "Welcome to Shoki (1/4)" to
                "A calm, distraction-free home screen.\n\n" +
                "• Tap any favorite app slot in the center to open it.\n" +
                "• Long-press a slot to assign, change, or clear it.",
            "App Drawer & Search (2/4)" to
                "Swipe up anywhere (or tap the clock) to open your full app list.\n\n" +
                "• The search bar sits at the bottom for easy thumb reach.\n" +
                "• Prefer it at the top? Change it anytime in Settings.",
            "Gestures & Shortcuts (3/4)" to
                "Navigate faster with simple gestures:\n\n" +
                "• Swipe down to expand notifications.\n" +
                "• Swipe left or right for custom app shortcuts.\n" +
                "• Tap the bottom corners for quick Phone & Camera access.",
            "Daily Focus & Settings (4/4)" to
                "Stay intentional every day:\n\n" +
                "• Tap \"+ Set today's focus…\" below the date to pin up to 3 daily goals.\n" +
                "• Tap ••• at the bottom center to open Settings for themes, alignment, and widgets."
        )

        val (title, message) = steps[step]
        val isLast = step == steps.lastIndex

        val builder = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(if (isLast) "Get Started" else "Next") { _, _ ->
                if (isLast) {
                    prefs.hasCompletedTour = true
                    maybePromptDefaultHomeOnFirstLaunch()
                } else {
                    showQuickTourStep(step + 1)
                }
            }

        if (step > 0) {
            builder.setNegativeButton("Back") { _, _ ->
                showQuickTourStep(step - 1)
            }
            builder.setNeutralButton("Skip") { _, _ ->
                prefs.hasCompletedTour = true
                maybePromptDefaultHomeOnFirstLaunch()
            }
        } else {
            builder.setNegativeButton("Skip") { _, _ ->
                prefs.hasCompletedTour = true
                maybePromptDefaultHomeOnFirstLaunch()
            }
        }

        val dialog = builder.create()
        dialog.setOnCancelListener {
            prefs.hasCompletedTour = true
            maybePromptDefaultHomeOnFirstLaunch()
        }
        activeDialog = dialog
        dialog.setOnDismissListener {
            if (activeDialog == dialog) {
                activeDialog = null
            }
        }
        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
    }

    private fun maybePromptDefaultHomeOnFirstLaunch() {
        if (prefs.hasPromptedDefaultHome || HomeRoleHelper.isDefaultHome(this)) {
            return
        }
        prefs.hasPromptedDefaultHome = true
        binding.rootLayout.post {
            if (isFinishing || isDestroyed || activeDialog?.isShowing == true) return@post
            if (HomeRoleHelper.isDefaultHome(this)) return@post

            val dialog = AlertDialog.Builder(this)
                .setTitle("Set Shoki as Default Home")
                .setMessage("Switch your default Home app to Shoki so Home gestures stay responsive and Recents doesn't drop back to your previous launcher.")
                .setPositiveButton("Set as Default") { _, _ ->
                    defaultHomeRequestSentAt = SystemClock.elapsedRealtime()
                    if (!HomeRoleHelper.requestDefaultHome(this, defaultHomeRoleLauncher)) {
                        defaultHomeRequestSentAt = 0L
                    }
                }
                .setNegativeButton("Not now", null)
                .create()
            activeDialog = dialog
            dialog.setOnDismissListener {
                if (activeDialog == dialog) {
                    activeDialog = null
                }
            }
            InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
        }
    }

    override fun onStart() {
        super.onStart()
        // AppRepository listener is kept alive across Activity lifecycle (onCreate/onDestroy)
        // to completely eliminate DiffUtil and layout passes during recent apps gesture transitions.
        if (::widgetShelfController.isInitialized) {
            widgetShelfController.onStart()
        }
    }

    override fun onStop() {
        if (::widgetShelfController.isInitialized) {
            widgetShelfController.onStop()
        }
        super.onStop()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (::widgetShelfController.isInitialized &&
            widgetShelfController.handleConfigureResult(requestCode, resultCode, data)
        ) {
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onResume() {
        super.onResume()
        isForeground = true
        isLaunchingApp = false
        AppLimitMonitorService.onLauncherResumed(this)
        AppLimitMonitorService.syncMonitoringState(this)
        if (!prefs.isWidgetsSectionEnabled && binding.widgetsContainer.isVisible) {
            closeWidgetsSection()
        }

        if (!hasCheckedPostNotifications &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            prefs.hasConfiguredLimits() &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            hasCheckedPostNotifications = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (prefs.theme != currentAppliedTheme) {
            recreate()
            return
        }
        if (hasWindowFocus()) {
            InsetsUtils.applyStatusBarBehavior(window, prefs.hideStatusBar, getThemeColor(R.attr.launcherBackground))
        }

        // Check if returning from Duolingo session
        if (duolingoLaunchTime > 0L) {
            val duration = System.currentTimeMillis() - duolingoLaunchTime
            duolingoLaunchTime = 0L
            if (duration >= 15_000L && !prefs.isDuolingoPracticedToday) {
                if (prefs.duolingoStreak > 0) {
                    prefs.duolingoStreak += 1
                }
                prefs.isDuolingoPracticedToday = true
                Toast.makeText(this, "Duolingo streak extended", Toast.LENGTH_SHORT).show()
            }
        }

        // Only refresh UI elements if settings or underlying state actually changed,
        // preventing main-thread layout thrashing during gesture navigation.
        val currentSlotCount = prefs.homeSlotsCount
        val currentTextSize = prefs.textSize
        val currentShowDuolingo = prefs.showDuolingoWidget
        val currentShowCalendar = prefs.showCalendarWidget
        val currentIsPro = prefs.isProUser
        val currentHiddenHash = prefs.hiddenPackages.hashCode()
        val currentShowDailyIntent = prefs.showDailyIntent
        val currentDailyFocusHash = prefs.getDailyFocusItems().hashCode()
        val currentShowScreenTime = prefs.showScreenTimeGlance
        val currentAlignment = prefs.appAlignment
        val currentSearchPosition = prefs.searchBarPosition

        val wasAppsStale = needsAppsRefreshOnResume
        needsAppsRefreshOnResume = false
        val pendingDailyRefresh = needsDailyRefreshOnResume
        needsDailyRefreshOnResume = false

        val slotsChanged = (currentSlotCount != lastAppliedSlotCount)
        val textChanged = (currentTextSize != lastAppliedTextSize)
        val alignmentChanged = (currentAlignment != lastAppliedAlignment)
        val searchPositionChanged = (currentSearchPosition != lastAppliedSearchPosition)
        val duolingoChanged = (currentShowDuolingo != lastAppliedShowDuolingo) ||
                (currentIsPro != lastAppliedIsPro) ||
                (prefs.duolingoStreak != lastAppliedDuolingoStreak) ||
                (prefs.isDuolingoPracticedToday != lastAppliedDuolingoPracticed)
        val calendarVisibilityChanged = (currentShowCalendar != lastAppliedShowCalendar) || (currentIsPro != lastAppliedIsPro)
        val hiddenAppsChanged = (currentHiddenHash != lastAppliedHiddenPackagesHash)
        val dailyIntentChanged = (currentShowDailyIntent != lastAppliedShowDailyIntent) ||
                (currentDailyFocusHash != lastAppliedDailyFocusHash) ||
                pendingDailyRefresh
        val screenTimeVisibilityChanged = (currentShowScreenTime != lastAppliedShowScreenTime)

        if (wasAppsStale || hiddenAppsChanged) {
            lastAppliedHiddenPackagesHash = currentHiddenHash
            val hiddenKeys = prefs.hiddenPackages
            val visibleApps = appRepo.getCachedApps().filterNot { hiddenKeys.contains(it.componentKey) }
            drawerAdapter.submitList(visibleApps, binding.etSearch.text?.toString().orEmpty())
        }

        if (wasAppsStale || slotsChanged || textChanged || alignmentChanged) {
            renderHomeSlots()
            updateTextSizes()
            applyAppAlignment()
        }

        if (searchPositionChanged) {
            applySearchBarPosition()
        }

        if (duolingoChanged) {
            renderDuolingoWidget()
        }

        if (dailyIntentChanged) {
            renderDailyIntent()
        }

        // Update synchronous view visibility now to prevent height jumps, then run background
        // UsageStats / Calendar IPC queries cleanly after the 120Hz Home transition settles.
        lastAppliedShowScreenTime = currentShowScreenTime
        if (!currentShowScreenTime) {
            binding.tvScreenTimeGlance.isVisible = false
        } else {
            binding.tvScreenTimeGlance.isVisible = true
            if (!UsageHelper.hasUsagePermission(this)) {
                val prompt = getString(R.string.screen_time_tap_enable)
                if (binding.tvScreenTimeGlance.text != prompt) {
                    binding.tvScreenTimeGlance.text = prompt
                }
            }
        }

        lastAppliedShowCalendar = currentShowCalendar
        lastAppliedIsPro = currentIsPro
        binding.layoutCalendarContainer.isVisible = currentIsPro && currentShowCalendar

        scheduleDeferredResumeRefresh(
            forceScreenTime = screenTimeVisibilityChanged || pendingDailyRefresh,
            forceCalendar = calendarVisibilityChanged || pendingDailyRefresh
        )
    }

    private fun scheduleDeferredResumeRefresh(forceScreenTime: Boolean, forceCalendar: Boolean) {
        deferredResumeRunnable?.let { binding.rootLayout.removeCallbacks(it) }
        val runnable = Runnable {
            if (!isForeground || isFinishing || isDestroyed) return@Runnable
            if (prefs.showScreenTimeGlance) {
                renderScreenTimeGlance(force = forceScreenTime)
            }
            loadTodayCalendarEvents(force = forceCalendar)
            inAppUpdateHelper?.checkForUpdates()
        }
        deferredResumeRunnable = runnable
        binding.rootLayout.postDelayed(runnable, 220L)
    }

    private fun updateSoftInputMode(forceNothing: Boolean = false) {
        val desiredAdjust = if (!forceNothing && binding.drawerContainer.isVisible && hasWindowFocus()) {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        } else {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        }
        val currentAdjust = window.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
        if (currentAdjust != desiredAdjust) {
            window.setSoftInputMode(desiredAdjust)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        updateSoftInputMode()
        if (hasFocus) {
            InsetsUtils.applyStatusBarBehavior(window, prefs.hideStatusBar, getThemeColor(R.attr.launcherBackground))
            ViewCompat.requestApplyInsets(binding.rootLayout)
        }
        // Intentionally no-op on focus loss to ensure system Power Menu (Restart/Power off),
        // incoming calls, and in-app emergency exit dialogs are NEVER forcibly dismissed.
    }

    override fun onPause() {
        isForeground = false
        isLaunchingApp = false
        updateSoftInputMode(forceNothing = true)
        deferredResumeRunnable?.let { binding.rootLayout.removeCallbacks(it) }
        deferredResumeRunnable = null
        super.onPause()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        // System Home gesture / button tapped: return immediately to home screen
        activeDialog?.dismiss()
        activeDialog = null
        if (binding.drawerContainer.isVisible) {
            closeDrawer()
        }
        if (binding.widgetsContainer.isVisible) {
            closeWidgetsSection()
        }
        handleLockoutIntent(intent)
    }

    private fun handleLockoutIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_DEMO_UPDATE, false) == true) {
            intent.removeExtra(EXTRA_DEMO_UPDATE)
            binding.rootLayout.post {
                inAppUpdateHelper?.showDemoUpdateDialog()
            }
            return
        }
        val blockedPkg = intent?.getStringExtra(EXTRA_LOCKOUT_PACKAGE) ?: return
        intent.removeExtra(EXTRA_LOCKOUT_PACKAGE)
        val usedMinutes = intent.getIntExtra(EXTRA_LOCKOUT_USED_MINUTES, 0)
        val limitMinutes = intent.getIntExtra(EXTRA_LOCKOUT_LIMIT_MINUTES, prefs.getAppScreenTimeLimit(blockedPkg))
        if (limitMinutes <= 0 || prefs.isAppSnoozed(blockedPkg)) return

        val app = appRepo.getCachedApps().firstOrNull { it.packageName == blockedPkg } ?: return
        showGentleLockoutDialog(app, usedMinutes.coerceAtLeast(limitMinutes), limitMinutes)
    }

    /**
     * WindowInsets padding ensures vivo Y53s waterdrop notch and gesture navigation bar
     * do not overlap text views.
     */
    private fun setupInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.homeContainer) { _, windowInsets ->
            // When SystemUI / notification RemoteInput opens the IME while launcher lacks focus
            // (especially on tablets where the shade is floating), skip home inset relayouts.
            if (!hasWindowFocus() && windowInsets.isVisible(WindowInsetsCompat.Type.ime())) {
                return@setOnApplyWindowInsetsListener windowInsets
            }
            val stableStatusInsets = windowInsets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())
            val cutoutInsets = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val navInsets = windowInsets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val resolvedTop = maxOf(stableStatusInsets.top, cutoutInsets.top)
            val bottomPad = maxOf(
                navInsets.bottom,
                resources.getDimensionPixelSize(R.dimen.home_bottom_padding_bottom)
            )

            if (isTwoPaneLandscape()) {
                val pad16 = (16 * resources.displayMetrics.density).toInt()
                binding.homeContainer.setPadding(navInsets.left, resolvedTop, navInsets.right, 0)
                binding.clockArea.setPadding(
                    binding.clockArea.paddingLeft,
                    pad16,
                    binding.clockArea.paddingRight,
                    binding.clockArea.paddingBottom
                )
            } else {
                binding.homeContainer.setPadding(navInsets.left, 0, navInsets.right, 0)
                binding.clockArea.setPadding(
                    binding.clockArea.paddingLeft,
                    resolvedTop,
                    binding.clockArea.paddingRight,
                    binding.clockArea.paddingBottom
                )
            }

            binding.bottomShortcutsContainer.setPadding(
                binding.bottomShortcutsContainer.paddingLeft,
                binding.bottomShortcutsContainer.paddingTop,
                binding.bottomShortcutsContainer.paddingRight,
                bottomPad
            )
            windowInsets
        }

        // Pad drawer search header and app list dynamically based on search bar position and IME
        ViewCompat.setOnApplyWindowInsetsListener(binding.drawerContainer) { _, windowInsets ->
            if (!binding.drawerContainer.isVisible || !hasWindowFocus()) {
                return@setOnApplyWindowInsetsListener windowInsets
            }
            val stableStatusInsets = windowInsets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())
            val cutoutInsets = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val navInsets = windowInsets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val imeInsets = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            val resolvedTop = maxOf(stableStatusInsets.top, cutoutInsets.top)
            val pad16 = (16 * resources.displayMetrics.density).toInt()
            val pad12 = (12 * resources.displayMetrics.density).toInt()
            val bottomInset = maxOf(navInsets.bottom, imeInsets.bottom)

            binding.drawerContainer.setPadding(
                navInsets.left,
                0,
                navInsets.right,
                0
            )

            if (prefs.searchBarPosition == Prefs.SEARCH_POSITION_BOTTOM) {
                binding.rvAppDrawer.setPadding(
                    binding.rvAppDrawer.paddingLeft,
                    resolvedTop,
                    binding.rvAppDrawer.paddingRight,
                    0
                )
                binding.searchHeader.setPadding(
                    binding.searchHeader.paddingLeft,
                    pad12,
                    binding.searchHeader.paddingRight,
                    if (imeInsets.bottom > navInsets.bottom) {
                        imeInsets.bottom + pad12
                    } else {
                        navInsets.bottom + pad16
                    }
                )
            } else {
                binding.searchHeader.setPadding(
                    binding.searchHeader.paddingLeft,
                    resolvedTop,
                    binding.searchHeader.paddingRight,
                    pad12
                )
                binding.rvAppDrawer.setPadding(
                    binding.rvAppDrawer.paddingLeft,
                    0,
                    binding.rvAppDrawer.paddingRight,
                    bottomInset
                )
            }
            windowInsets
        }

        ViewCompat.setOnApplyWindowInsetsListener(binding.widgetsContainer) { _, windowInsets ->
            val stableStatusInsets = windowInsets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())
            val cutoutInsets = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val navInsets = windowInsets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val resolvedTop = maxOf(stableStatusInsets.top, cutoutInsets.top)
            val pad12 = (12 * resources.displayMetrics.density).toInt()
            val pad24 = (24 * resources.displayMetrics.density).toInt()
            val homePadH = resources.getDimensionPixelSize(R.dimen.home_padding_horizontal)

            binding.widgetsContainer.setPadding(navInsets.left, 0, navInsets.right, 0)
            binding.widgetsHeader.setPadding(homePadH, resolvedTop + pad12, homePadH, pad12)
            binding.widgetsListContainer.setPadding(
                homePadH,
                binding.widgetsListContainer.paddingTop,
                homePadH,
                navInsets.bottom + pad24
            )
            windowInsets
        }
    }

    private fun applySearchBarPosition() {
        val position = prefs.searchBarPosition
        lastAppliedSearchPosition = position
        val targetIndex = if (position == Prefs.SEARCH_POSITION_BOTTOM) 1 else 0
        if (binding.drawerContainer.indexOfChild(binding.searchHeader) != targetIndex) {
            binding.drawerContainer.removeView(binding.searchHeader)
            binding.drawerContainer.addView(binding.searchHeader, targetIndex)
        }
        if (::drawerLayoutManager.isInitialized) {
            updateDrawerLayoutDirection(binding.etSearch.text?.toString().orEmpty())
        }
        ViewCompat.requestApplyInsets(binding.drawerContainer)
    }

    private fun updateDrawerLayoutDirection(query: String) {
        val shouldReverse = prefs.searchBarPosition == Prefs.SEARCH_POSITION_BOTTOM &&
            query.trim().isNotEmpty()
        if (drawerLayoutManager.reverseLayout != shouldReverse) {
            drawerLayoutManager.reverseLayout = shouldReverse
            binding.rvAppDrawer.scrollToPosition(0)
        }
    }

    private fun setupRecyclerView() {
        drawerAdapter = AppListAdapter(
            onAppClick = { app ->
                launchApp(app)
                closeDrawer()
            },
            onAppLongClick = { app ->
                showAppActionsDialog(app)
            }
        )

        val spanCount = resources.getInteger(R.integer.drawer_span_count).coerceAtLeast(1)
        drawerLayoutManager = GridLayoutManager(this@MainActivity, spanCount)
        binding.rvAppDrawer.apply {
            layoutManager = drawerLayoutManager
            adapter = drawerAdapter
            setHasFixedSize(true)
            itemAnimator = null // Disable animations for instant rendering
        }

        applyAppAlignment()

        // Immediately populate from persistent disk cache so apps are visible on frame zero
        val cached = appRepo.getCachedApps()
        if (cached.isNotEmpty()) {
            val hiddenKeys = prefs.hiddenPackages
            val visibleApps = cached.filterNot { hiddenKeys.contains(it.componentKey) }
            drawerAdapter.submitList(visibleApps)
        }
    }

    private fun setupSearch() {
        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString().orEmpty()
                binding.btnClearSearch.isVisible = query.isNotEmpty()
                updateDrawerLayoutDirection(query)
                drawerAdapter.filter(query)

                val displayed = drawerAdapter.getDisplayedApps()
                binding.tvEmptyApps.isVisible = displayed.isEmpty()
                if (query.trim().isNotEmpty() && displayed.isNotEmpty()) {
                    binding.rvAppDrawer.scrollToPosition(0)
                }

                // Auto-launch single search result if enabled (Pro)
                if (prefs.isProUser && prefs.autoLaunchSingleResult && displayed.size == 1 && query.isNotEmpty()) {
                    launchApp(displayed[0])
                    closeDrawer()
                }
            }
        })

        binding.btnClearSearch.setOnClickListener {
            binding.etSearch.text?.clear()
        }
    }

    private fun setupGestures() {
        val gestureCallbacks = object : GestureHandler.Callbacks {
            override fun onSwipeUp() {
                openDrawer()
            }

            override fun onSwipeDown() {
                handleSwipeDownNotifications()
            }

            override fun onSwipeLeft() {
                val dir = prefs.widgetSwipeDirection
                if (prefs.isWidgetsSectionEnabled &&
                    (dir == Prefs.WIDGET_SWIPE_LEFT || dir == Prefs.WIDGET_SWIPE_BOTH)
                ) {
                    openWidgetsSection()
                } else {
                    handleCustomShortcut(prefs.shortcutSwipeLeft)
                }
            }

            override fun onSwipeRight() {
                val dir = prefs.widgetSwipeDirection
                if (prefs.isWidgetsSectionEnabled &&
                    (dir == Prefs.WIDGET_SWIPE_RIGHT || dir == Prefs.WIDGET_SWIPE_BOTH)
                ) {
                    openWidgetsSection()
                } else {
                    handleCustomShortcut(prefs.shortcutSwipeRight)
                }
            }
        }

        gestureHandler = GestureHandler(this, gestureCallbacks)
        binding.homeContainer.setOnTouchListener(gestureHandler)

        // Tapping the clock opens the Clock app; tapping empty space in clockArea opens the app drawer
        binding.clockTime.setOnClickListener {
            openClockApp()
        }
        binding.clockArea.setOnClickListener {
            openDrawer()
        }
    }

    private fun isWidgetSwipeDirection(isSwipeRight: Boolean): Boolean {
        if (!prefs.isWidgetsSectionEnabled) return false
        val dir = prefs.widgetSwipeDirection
        return if (isSwipeRight) {
            dir == Prefs.WIDGET_SWIPE_RIGHT || dir == Prefs.WIDGET_SWIPE_BOTH
        } else {
            dir == Prefs.WIDGET_SWIPE_LEFT || dir == Prefs.WIDGET_SWIPE_BOTH
        }
    }

    private fun prepareDrawerForTransition(initialTranslationY: Float) {
        binding.drawerContainer.animate().cancel()
        binding.homeContainer.animate().cancel()
        binding.drawerContainer.alpha = 1f
        binding.drawerContainer.translationY = initialTranslationY
        binding.drawerContainer.visibility = View.VISIBLE
        updateSoftInputMode()
        ViewCompat.requestApplyInsets(binding.drawerContainer)
    }

    private fun prepareWidgetsForTransition(initialTranslationX: Float) {
        widgetShelfController.onStart()
        if (binding.widgetsListContainer.childCount == 0 && prefs.getHostedWidgets().isNotEmpty()) {
            widgetShelfController.renderWidgets()
        }
        binding.widgetsContainer.animate().cancel()
        binding.homeContainer.animate().cancel()
        binding.widgetsContainer.alpha = 1f
        binding.widgetsContainer.translationX = initialTranslationX
        binding.widgetsContainer.visibility = View.VISIBLE
        ViewCompat.requestApplyInsets(binding.widgetsContainer)
    }

    private fun settleDrawer(open: Boolean, velocityY: Float = 0f) {
        val rootHeight = binding.rootLayout.height.takeIf { it > 0 }?.toFloat()
            ?: resources.displayMetrics.heightPixels.toFloat()
        val targetY = if (open) 0f else rootHeight
        val distance = abs(targetY - binding.drawerContainer.translationY)
        val duration = if (abs(velocityY) > 1200f) {
            135L
        } else {
            ((distance / rootHeight) * 200f).toLong().coerceIn(110L, 210L)
        }

        if (!open) {
            updateSoftInputMode(forceNothing = true)
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(binding.etSearch.windowToken, 0)
            binding.etSearch.text?.clear()
            binding.etSearch.clearFocus()
            if (prefs.hideStatusBar) {
                InsetsUtils.applyStatusBarBehavior(window, true)
                binding.rootLayout.postDelayed({
                    if (!isFinishing && !isDestroyed && prefs.hideStatusBar && hasWindowFocus()) {
                        InsetsUtils.applyStatusBarBehavior(window, true)
                    }
                }, 160L)
            }
        }

        binding.homeContainer.animate()
            .alpha(if (open) 0.65f else 1f)
            .setDuration(duration)
            .setInterpolator(smoothInterpolator)
            .start()

        binding.drawerContainer.animate()
            .translationY(targetY)
            .setDuration(duration)
            .setInterpolator(smoothInterpolator)
            .withLayer()
            .withEndAction {
                if (open) {
                    if (prefs.autoOpenKeyboard &&
                        binding.drawerContainer.isVisible &&
                        !isFinishing &&
                        !isDestroyed
                    ) {
                        binding.etSearch.requestFocus()
                        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                        imm?.showSoftInput(binding.etSearch, InputMethodManager.SHOW_IMPLICIT)
                    }
                } else {
                    binding.drawerContainer.visibility = View.GONE
                    binding.drawerContainer.translationY = 0f
                    binding.homeContainer.alpha = 1f
                }
            }
            .start()
    }

    private fun settleWidgets(open: Boolean, slideSign: Float, velocityX: Float = 0f) {
        val rootWidth = binding.rootLayout.width.takeIf { it > 0 }?.toFloat()
            ?: resources.displayMetrics.widthPixels.toFloat()
        val targetX = if (open) 0f else slideSign * rootWidth
        val distance = abs(targetX - binding.widgetsContainer.translationX)
        val duration = if (abs(velocityX) > 1200f) {
            140L
        } else {
            ((distance / rootWidth) * 210f).toLong().coerceIn(115L, 220L)
        }

        if (!open) {
            widgetShelfController.exitEditModeIfActive()
        }

        binding.homeContainer.animate()
            .alpha(if (open) 0.65f else 1f)
            .setDuration(duration)
            .setInterpolator(smoothInterpolator)
            .start()

        binding.widgetsContainer.animate()
            .translationX(targetX)
            .setDuration(duration)
            .setInterpolator(smoothInterpolator)
            .withLayer()
            .withEndAction {
                if (!open) {
                    binding.widgetsContainer.visibility = View.GONE
                    binding.widgetsContainer.translationX = 0f
                    binding.homeContainer.alpha = 1f
                }
            }
            .start()
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (activeDialog != null) {
            return super.dispatchTouchEvent(ev)
        }

        // Continue active home-originated open drags even after the target overlay becomes visible
        if (dragMode != DragMode.OPEN_DRAWER && dragMode != DragMode.OPEN_WIDGETS) {
            if (binding.drawerContainer.isVisible) {
                return dispatchDrawerTouchEvent(ev)
            }
            if (binding.widgetsContainer.isVisible) {
                return dispatchWidgetsTouchEvent(ev)
            }
        }

        val handler = gestureHandler ?: return super.dispatchTouchEvent(ev)
        val slop = ViewConfiguration.get(this).scaledTouchSlop.toFloat()

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStartX = ev.x
                touchStartY = ev.y
                isInterceptingSwipe = false
                dragMode = DragMode.NONE
                recycleVelocityTracker()
        inAppUpdateHelper?.onDestroy()
        inAppUpdateHelper = null
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
                handler.onTouch(binding.homeContainer, ev)
                return super.dispatchTouchEvent(ev)
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                val dx = ev.x - touchStartX
                val dy = ev.y - touchStartY

                if (!isInterceptingSwipe && (abs(dx) > slop * 1.5f || abs(dy) > slop * 1.5f)) {
                    isInterceptingSwipe = true
                    val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()

                    if (abs(dy) >= abs(dx) && dy < 0f) {
                        dragMode = DragMode.OPEN_DRAWER
                        val rootH = binding.rootLayout.height.takeIf { it > 0 }?.toFloat()
                            ?: resources.displayMetrics.heightPixels.toFloat()
                        prepareDrawerForTransition(rootH)
                    } else if (abs(dx) > abs(dy) && isWidgetSwipeDirection(isSwipeRight = dx > 0f)) {
                        dragMode = DragMode.OPEN_WIDGETS
                        widgetSlideSign = if (dx > 0f) -1f else 1f
                        val rootW = binding.rootLayout.width.takeIf { it > 0 }?.toFloat()
                            ?: resources.displayMetrics.widthPixels.toFloat()
                        prepareWidgetsForTransition(widgetSlideSign * rootW)
                    }
                }

                when (dragMode) {
                    DragMode.OPEN_DRAWER -> {
                        val rootH = binding.rootLayout.height.takeIf { it > 0 }?.toFloat()
                            ?: resources.displayMetrics.heightPixels.toFloat()
                        val ty = (rootH + dy).coerceIn(0f, rootH)
                        binding.drawerContainer.translationY = ty
                        val progress = 1f - (ty / rootH)
                        binding.homeContainer.alpha = 1f - (0.35f * progress)
                        return true
                    }
                    DragMode.OPEN_WIDGETS -> {
                        val rootW = binding.rootLayout.width.takeIf { it > 0 }?.toFloat()
                            ?: resources.displayMetrics.widthPixels.toFloat()
                        val tx = if (widgetSlideSign < 0f) {
                            (-rootW + dx).coerceIn(-rootW, 0f)
                        } else {
                            (rootW + dx).coerceIn(0f, rootW)
                        }
                        binding.widgetsContainer.translationX = tx
                        val progress = 1f - (abs(tx) / rootW)
                        binding.homeContainer.alpha = 1f - (0.35f * progress)
                        return true
                    }
                    else -> {
                        if (isInterceptingSwipe) {
                            handler.onTouch(binding.homeContainer, ev)
                            return true
                        }
                        handler.onTouch(binding.homeContainer, ev)
                        return super.dispatchTouchEvent(ev)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocityTracker?.addMovement(ev)
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                val vy = velocityTracker?.yVelocity ?: 0f
                recycleVelocityTracker()
        inAppUpdateHelper?.onDestroy()
        inAppUpdateHelper = null

                when (dragMode) {
                    DragMode.OPEN_DRAWER -> {
                        val rootH = binding.rootLayout.height.takeIf { it > 0 }?.toFloat()
                            ?: resources.displayMetrics.heightPixels.toFloat()
                        val shouldOpen = ev.actionMasked == MotionEvent.ACTION_UP &&
                            (vy < -550f || (vy <= 350f && binding.drawerContainer.translationY < rootH * 0.78f))
                        settleDrawer(shouldOpen, vy)
                        dragMode = DragMode.NONE
                        isInterceptingSwipe = false
                        return true
                    }
                    DragMode.OPEN_WIDGETS -> {
                        val rootW = binding.rootLayout.width.takeIf { it > 0 }?.toFloat()
                            ?: resources.displayMetrics.widthPixels.toFloat()
                        val towardCenterVel = vx * -widgetSlideSign
                        val shouldOpen = ev.actionMasked == MotionEvent.ACTION_UP &&
                            (towardCenterVel > 550f ||
                                (towardCenterVel >= -350f && abs(binding.widgetsContainer.translationX) < rootW * 0.78f))
                        settleWidgets(shouldOpen, widgetSlideSign, vx)
                        dragMode = DragMode.NONE
                        isInterceptingSwipe = false
                        return true
                    }
                    else -> {
                        handler.onTouch(binding.homeContainer, ev)
                        val wasIntercepting = isInterceptingSwipe
                        isInterceptingSwipe = false
                        if (wasIntercepting && ev.actionMasked == MotionEvent.ACTION_UP) {
                            return true
                        }
                        return super.dispatchTouchEvent(ev)
                    }
                }
            }
            else -> {
                handler.onTouch(binding.homeContainer, ev)
                return super.dispatchTouchEvent(ev)
            }
        }
    }

    private fun dispatchDrawerTouchEvent(ev: MotionEvent): Boolean {
        val slop = ViewConfiguration.get(this).scaledTouchSlop.toFloat()
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStartX = ev.x
                touchStartY = ev.y
                dragMode = DragMode.NONE
                recycleVelocityTracker()
        inAppUpdateHelper?.onDestroy()
        inAppUpdateHelper = null
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
                return super.dispatchTouchEvent(ev)
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                val dx = ev.x - touchStartX
                val dy = ev.y - touchStartY
                if (dragMode == DragMode.NONE &&
                    dy > slop * 1.5f &&
                    abs(dy) > abs(dx) * 1.2f &&
                    !binding.rvAppDrawer.canScrollVertically(-1)
                ) {
                    dragMode = DragMode.CLOSE_DRAWER
                    val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.hideSoftInputFromWindow(binding.etSearch.windowToken, 0)
                }
                if (dragMode == DragMode.CLOSE_DRAWER) {
                    val rootH = binding.rootLayout.height.takeIf { it > 0 }?.toFloat()
                        ?: resources.displayMetrics.heightPixels.toFloat()
                    val ty = dy.coerceAtLeast(0f)
                    binding.drawerContainer.translationY = ty
                    binding.homeContainer.alpha = 0.65f + (0.35f * (ty / rootH).coerceIn(0f, 1f))
                    return true
                }
                return super.dispatchTouchEvent(ev)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragMode == DragMode.CLOSE_DRAWER) {
                    velocityTracker?.addMovement(ev)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vy = velocityTracker?.yVelocity ?: 0f
                    recycleVelocityTracker()
        inAppUpdateHelper?.onDestroy()
        inAppUpdateHelper = null
                    val rootH = binding.rootLayout.height.takeIf { it > 0 }?.toFloat()
                        ?: resources.displayMetrics.heightPixels.toFloat()
                    val shouldClose = ev.actionMasked == MotionEvent.ACTION_UP &&
                        (vy > 550f || (vy >= -350f && binding.drawerContainer.translationY > rootH * 0.22f))
                    settleDrawer(!shouldClose, vy)
                    dragMode = DragMode.NONE
                    return true
                }
                recycleVelocityTracker()
        inAppUpdateHelper?.onDestroy()
        inAppUpdateHelper = null
                return super.dispatchTouchEvent(ev)
            }
            else -> return super.dispatchTouchEvent(ev)
        }
    }

    private fun dispatchWidgetsTouchEvent(ev: MotionEvent): Boolean {
        if (widgetShelfController.isInEditMode()) {
            return super.dispatchTouchEvent(ev)
        }
        val slop = ViewConfiguration.get(this).scaledTouchSlop.toFloat()
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStartX = ev.x
                touchStartY = ev.y
                dragMode = DragMode.NONE
                recycleVelocityTracker()
        inAppUpdateHelper?.onDestroy()
        inAppUpdateHelper = null
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
                return super.dispatchTouchEvent(ev)
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                val dx = ev.x - touchStartX
                val dy = ev.y - touchStartY
                if (dragMode == DragMode.NONE &&
                    abs(dx) > slop * 1.5f &&
                    abs(dx) > abs(dy) * 1.35f
                ) {
                    val closingMatchesSide = dx < 0f ||
                        prefs.widgetSwipeDirection == Prefs.WIDGET_SWIPE_BOTH ||
                        (widgetSlideSign > 0f && dx > 0f)
                    if (closingMatchesSide) {
                        dragMode = DragMode.CLOSE_WIDGETS
                        widgetSlideSign = if (dx < 0f) -1f else 1f
                        val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                    }
                }
                if (dragMode == DragMode.CLOSE_WIDGETS) {
                    val rootW = binding.rootLayout.width.takeIf { it > 0 }?.toFloat()
                        ?: resources.displayMetrics.widthPixels.toFloat()
                    val tx = if (widgetSlideSign < 0f) {
                        dx.coerceIn(-rootW, 0f)
                    } else {
                        dx.coerceIn(0f, rootW)
                    }
                    binding.widgetsContainer.translationX = tx
                    binding.homeContainer.alpha = 0.65f + (0.35f * (abs(tx) / rootW).coerceIn(0f, 1f))
                    return true
                }
                return super.dispatchTouchEvent(ev)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragMode == DragMode.CLOSE_WIDGETS) {
                    velocityTracker?.addMovement(ev)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = velocityTracker?.xVelocity ?: 0f
                    recycleVelocityTracker()
        inAppUpdateHelper?.onDestroy()
        inAppUpdateHelper = null
                    val rootW = binding.rootLayout.width.takeIf { it > 0 }?.toFloat()
                        ?: resources.displayMetrics.widthPixels.toFloat()
                    val towardEdgeVel = vx * widgetSlideSign
                    val shouldClose = ev.actionMasked == MotionEvent.ACTION_UP &&
                        (towardEdgeVel > 550f ||
                            (towardEdgeVel >= -350f && abs(binding.widgetsContainer.translationX) > rootW * 0.22f))
                    settleWidgets(!shouldClose, widgetSlideSign, vx)
                    dragMode = DragMode.NONE
                    return true
                }
                recycleVelocityTracker()
        inAppUpdateHelper?.onDestroy()
        inAppUpdateHelper = null
                return super.dispatchTouchEvent(ev)
            }
            else -> return super.dispatchTouchEvent(ev)
        }
    }

    private fun setupShortcuts() {
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    private fun setupHomeLayoutAutoFit() {
        binding.homeMiddleContainer.addOnLayoutChangeListener { view, _, top, _, bottom, _, oldTop, _, oldBottom ->
            val newHeight = bottom - top
            val oldHeight = oldBottom - oldTop
            if (newHeight > 0 && newHeight != oldHeight) {
                view.post {
                    if (!isFinishing && !isDestroyed) {
                        applySlotSizing()
                    }
                }
            }
        }
    }

    private fun updateTextSizes() {
        lastAppliedTextSize = prefs.textSize
        val tabletBoost = if (ScreenUtils.isTablet(this)) 2f else 0f
        val drawerSize = when (prefs.textSize) {
            Prefs.TEXT_SIZE_SMALL -> 17f + tabletBoost
            Prefs.TEXT_SIZE_LARGE -> 23f + tabletBoost
            else -> 20f + tabletBoost
        }

        drawerAdapter.setTextSizeSp(drawerSize)
        slotsNeedResize = true
        applySlotSizing()
    }

    private fun measureSingleLineTextHeightPx(sampleTv: TextView, textSizeSp: Float): Int {
        val scaledPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            textSizeSp,
            resources.displayMetrics
        )
        val paint = TextPaint(sampleTv.paint).apply {
            textSize = scaledPx
        }
        val builder = StaticLayout.Builder
            .obtain("Ay", 0, 2, paint, 10_000)
            .setIncludePad(sampleTv.includeFontPadding)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setUseLineSpacingFromFallbacks(sampleTv.isFallbackLineSpacing)
        }
        return builder.build().height
    }

    /**
     * Applies user-selected slot text size and vertical padding, automatically compacting
     * vertical spacing (and font size only if needed) so slots never clip or overlap
     * the top clock/tasks section on compact screens such as Galaxy S24.
     */
    private fun applySlotSizing() {
        val container = binding.slotsContainer
        val slotCount = container.childCount
        if (slotCount == 0) return

        val availableHeight = binding.homeMiddleContainer.height
        if (!slotsNeedResize &&
            availableHeight > 0 &&
            availableHeight == lastFittedAvailableHeight &&
            slotCount == lastFittedSlotCount &&
            prefs.textSize == lastFittedTextSize
        ) {
            return
        }

        val firstTv = container.getChildAt(0)?.findViewById<TextView>(R.id.tvSlotName)
            ?: (container.getChildAt(0) as? TextView)
            ?: return

        val tabletBoost = if (ScreenUtils.isTablet(this)) 2f else 0f
        val baseTextSizeSp = when (prefs.textSize) {
            Prefs.TEXT_SIZE_SMALL -> 22f + tabletBoost
            Prefs.TEXT_SIZE_LARGE -> 30f + tabletBoost
            else -> 26f + tabletBoost
        }
        val baseVerticalPaddingDp = when {
            slotCount > 7 -> 6
            slotCount > 5 -> 8
            else -> 12
        }

        val density = resources.displayMetrics.density
        val horizPadPx = resources.getDimensionPixelSize(R.dimen.slot_padding_horizontal)
        val basePadPx = (baseVerticalPaddingDp * density).toInt()
        val minPadPx = (2 * density).toInt()

        var chosenSp = baseTextSizeSp
        var chosenPadPx = basePadPx

        if (availableHeight > 0) {
            val safetyMarginPx = (8 * density).toInt()
            val maxAllowedHeight = (availableHeight - safetyMarginPx).coerceAtLeast(0)
            val baseLineHeight = measureSingleLineTextHeightPx(firstTv, chosenSp)
            val neededAtPreferred = slotCount * (baseLineHeight + 2 * basePadPx)

            if (neededAtPreferred > maxAllowedHeight) {
                val perSlotAvailable = maxAllowedHeight / slotCount
                val fittedPadPx = ((perSlotAvailable - baseLineHeight) / 2).coerceAtLeast(minPadPx)
                if (slotCount * (baseLineHeight + 2 * fittedPadPx) <= maxAllowedHeight) {
                    chosenPadPx = fittedPadPx
                } else {
                    chosenPadPx = minPadPx
                    while (chosenSp > 14f) {
                        chosenSp = (chosenSp - 1f).coerceAtLeast(14f)
                        val nextLineHeight = measureSingleLineTextHeightPx(firstTv, chosenSp)
                        if (slotCount * (nextLineHeight + 2 * chosenPadPx) <= maxAllowedHeight) {
                            break
                        }
                    }
                }
            }
        }

        val targetTextPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            chosenSp,
            resources.displayMetrics
        )

        for (i in 0 until slotCount) {
            val child = container.getChildAt(i)
            val tv = child?.findViewById<TextView>(R.id.tvSlotName) ?: (child as? TextView) ?: continue
            if (abs(tv.textSize - targetTextPx) > 0.5f) {
                tv.textSize = chosenSp
            }
            if (tv.paddingLeft != horizPadPx || tv.paddingTop != chosenPadPx ||
                tv.paddingRight != horizPadPx || tv.paddingBottom != chosenPadPx
            ) {
                tv.setPadding(horizPadPx, chosenPadPx, horizPadPx, chosenPadPx)
            }
        }
        if (availableHeight > 0) {
            lastFittedAvailableHeight = availableHeight
            lastFittedSlotCount = slotCount
            lastFittedTextSize = prefs.textSize
            slotsNeedResize = false
        }
    }

    private fun applyAppAlignment() {
        val alignment = prefs.appAlignment
        lastAppliedAlignment = alignment
        val gravity = when (alignment) {
            Prefs.ALIGNMENT_CENTER -> Gravity.CENTER
            Prefs.ALIGNMENT_RIGHT -> Gravity.END or Gravity.CENTER_VERTICAL
            else -> Gravity.START or Gravity.CENTER_VERTICAL
        }

        for (i in 0 until binding.slotsContainer.childCount) {
            val tv = binding.slotsContainer.getChildAt(i)?.findViewById<TextView>(R.id.tvSlotName)
            tv?.gravity = gravity
        }

        drawerAdapter.setTextAlignmentGravity(gravity)
        binding.etSearch.gravity = gravity
    }

    // =========================================================================
    // GOOGLE CALENDAR DAILY EVENTS WIDGET (PRO)
    // =========================================================================

    private fun setupCalendarWidget() {
        binding.clockDate.setOnClickListener {
            openGoogleCalendarApp()
        }
        binding.btnConnectCalendar.setOnClickListener {
            if (!prefs.isProUser) {
                showProShowcaseDialog("Google Calendar daily events widget is a Shoki Pro feature.")
                return@setOnClickListener
            }
            calendarPermissionLauncher.launch(Manifest.permission.READ_CALENDAR)
        }
        binding.layoutCalendarContainer.setOnClickListener {
            if (!prefs.isProUser) {
                showProShowcaseDialog("Google Calendar daily events widget is a Shoki Pro feature.")
                return@setOnClickListener
            }
            openGoogleCalendarApp()
        }
        registerCalendarObserver()
        loadTodayCalendarEvents(force = true)
    }

    private fun registerCalendarObserver() {
        if (calendarObserver != null) return
        val hasPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) return

        calendarObserver = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                loadTodayCalendarEvents(force = true)
            }
        }
        try {
            contentResolver.registerContentObserver(
                CalendarContract.Events.CONTENT_URI,
                true,
                calendarObserver!!
            )
        } catch (e: Exception) {
            // Defensive
        }
    }

    private fun unregisterCalendarObserver() {
        calendarObserver?.let {
            try {
                contentResolver.unregisterContentObserver(it)
            } catch (e: Exception) {}
            calendarObserver = null
        }
    }

    private fun loadTodayCalendarEvents(force: Boolean = false) {
        if (!prefs.isProUser || !prefs.showCalendarWidget) {
            binding.layoutCalendarContainer.isVisible = false
            return
        }
        binding.layoutCalendarContainer.isVisible = true

        val hasPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasPermission) {
            binding.btnConnectCalendar.isVisible = true
            binding.layoutCalendarEvents.removeAllViews()
            binding.tvNoEvents.isVisible = false
            return
        }

        binding.btnConnectCalendar.isVisible = false

        val now = System.currentTimeMillis()
        if (!force && (now - lastCalendarQueryTime < 120_000L)) {
            return
        }
        lastCalendarQueryTime = now

        // Query Calendar ContentResolver in background thread to prevent UI thread frame drops
        appRepo.executeInBackground {
            val events = CalendarRepository.getTodayEvents(this@MainActivity)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    renderCalendarEvents(events)
                }
            }
        }
    }

    private fun renderCalendarEvents(events: List<CalendarEventModel>) {
        binding.layoutCalendarEvents.removeAllViews()
        // If there are no events today, keep the widget completely empty (no "No events today" clutter)
        binding.tvNoEvents.isVisible = false

        if (events.isNotEmpty()) {
            val inflater = LayoutInflater.from(this)
            val maxDisplay = 4
            val displayEvents = events.take(maxDisplay)

            for (event in displayEvents) {
                val eventBinding = ItemCalendarEventBinding.inflate(inflater, binding.layoutCalendarEvents, false)
                eventBinding.tvEventTime.text = event.getFormattedTime()
                eventBinding.tvEventTitle.text = event.title
                eventBinding.root.setOnClickListener {
                    openGoogleCalendarApp(event.startMillis)
                }
                binding.layoutCalendarEvents.addView(eventBinding.root)
            }

            if (events.size > maxDisplay) {
                val moreTv = TextView(this).apply {
                    text = "+ ${events.size - maxDisplay} more events"
                    textSize = 12f
                    setTextColor(getThemeColor(R.attr.secondaryTextColor))
                    setPadding(0, 4, 0, 4)
                    setOnClickListener { openGoogleCalendarApp() }
                }
                binding.layoutCalendarEvents.addView(moreTv)
            }
        }
    }

    private fun openGoogleCalendarApp(timeMillis: Long = System.currentTimeMillis()) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                data = ContentUris.appendId(CalendarContract.CONTENT_URI.buildUpon().appendPath("time"), timeMillis).build()
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            try {
                val selectorIntent = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(selectorIntent)
            } catch (e2: Exception) {
                try {
                    val launchIntent = packageManager.getLaunchIntentForPackage("com.google.android.calendar")
                    if (launchIntent != null) {
                        startActivity(launchIntent)
                    } else {
                        Toast.makeText(this, "Could not open Calendar", Toast.LENGTH_SHORT).show()
                    }
                } catch (e3: Exception) {
                    Toast.makeText(this, "Could not open Calendar", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun openClockApp() {
        try {
            val intent = Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            val clockPackages = listOf(
                "com.google.android.deskclock",
                "com.sec.android.app.clockpackage",
                "com.android.deskclock",
                "com.oneplus.deskclock",
                "com.coloros.alarmclock",
                "com.vivo.alarmclock",
                "com.bbk.alarmclock"
            )
            for (pkg in clockPackages) {
                val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
                if (launchIntent != null) {
                    try {
                        startActivity(launchIntent)
                        return
                    } catch (_: Exception) {
                    }
                }
            }
            Toast.makeText(this, "Could not open Clock", Toast.LENGTH_SHORT).show()
        }
    }

    // =========================================================================
    // DUOLINGO STREAK WIDGET (PRO)
    // =========================================================================

    private fun setupDuolingoWidget() {
        binding.layoutDuolingoWidget.setOnClickListener {
            if (!prefs.isProUser) {
                showProShowcaseDialog("Duolingo streak widget is a Shoki Pro feature.")
                return@setOnClickListener
            }
            if (prefs.duolingoStreak <= 0) {
                // If streak is not set yet, prompt user immediately with setup dialog
                showDuolingoEditDialog()
            } else {
                openDuolingoApp()
            }
        }
        binding.layoutDuolingoWidget.setOnLongClickListener {
            if (!prefs.isProUser) {
                showProShowcaseDialog("Duolingo streak widget is a Shoki Pro feature.")
                return@setOnLongClickListener true
            }
            vibrateTick()
            showDuolingoEditDialog()
            true
        }
        renderDuolingoWidget()
    }

    private fun renderDuolingoWidget() {
        lastAppliedShowDuolingo = prefs.showDuolingoWidget
        lastAppliedIsPro = prefs.isProUser
        lastAppliedDuolingoStreak = prefs.duolingoStreak
        lastAppliedDuolingoPracticed = prefs.isDuolingoPracticedToday

        if (!prefs.isProUser || !prefs.showDuolingoWidget) {
            binding.layoutDuolingoWidget.isVisible = false
            return
        }
        binding.layoutDuolingoWidget.isVisible = true

        val streak = prefs.duolingoStreak
        val isPracticed = prefs.isDuolingoPracticedToday

        binding.tvDuolingoStreak.text = if (streak > 0) streak.toString() else "Set"
        if (isPracticed) {
            // Practiced today: Fire icon is lit (RED)
            binding.ivDuolingoFlame.setImageResource(R.drawable.ic_flame)
            binding.tvDuolingoStreak.setTextColor(getThemeColor(R.attr.primaryTextColor))
        } else {
            // Not practiced yet today: Fire icon is unlit (GREY)
            binding.ivDuolingoFlame.setImageResource(R.drawable.ic_flame_grey)
            binding.tvDuolingoStreak.setTextColor(getThemeColor(R.attr.secondaryTextColor))
        }
    }

    private fun openDuolingoApp() {
        val duoPackage = "com.duolingo"
        val launchIntent = packageManager.getLaunchIntentForPackage(duoPackage)
        if (launchIntent != null) {
            duolingoLaunchTime = System.currentTimeMillis()
            startActivity(launchIntent)
        } else {
            Toast.makeText(this, R.string.duolingo_not_installed, Toast.LENGTH_SHORT).show()
            showDuolingoEditDialog()
        }
    }

    private fun showDuolingoEditDialog() {
        val dialog = Dialog(this)
        val dialogBinding = DialogDuolingoEditBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout(
            ScreenUtils.getDialogWidth(this, 480),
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
            openDuolingoApp()
        }

        dialogBinding.btnCancelDuolingo.setOnClickListener {
            dialog.dismiss()
        }

        dialogBinding.btnSaveDuolingo.setOnClickListener {
            val count = dialogBinding.etStreakCount.text.toString().toIntOrNull() ?: prefs.duolingoStreak
            prefs.duolingoStreak = count
            prefs.isDuolingoPracticedToday = dialogBinding.switchPracticedToday.isChecked
            renderDuolingoWidget()
            dialog.dismiss()
        }

        activeDialog = dialog
        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
    }

    // =========================================================================
    // DAILY FOCUS INTENT & SCRATCHPAD (UP TO 3 ITEMS)
    // =========================================================================

    private fun setupDailyIntent() {
        binding.layoutDailyIntentEmpty.setOnClickListener {
            showDailyIntentDialog()
        }
        renderDailyIntent()
    }

    private fun renderDailyIntent() {
        lastAppliedShowDailyIntent = prefs.showDailyIntent
        val items = prefs.getDailyFocusItems()
        lastAppliedDailyFocusHash = items.hashCode()

        if (!prefs.showDailyIntent) {
            binding.layoutDailyIntent.isVisible = false
            return
        }
        binding.layoutDailyIntent.isVisible = true

        binding.layoutDailyIntentItems.removeAllViews()

        if (items.isEmpty()) {
            binding.layoutDailyIntentEmpty.isVisible = true
        } else {
            binding.layoutDailyIntentEmpty.isVisible = false

            for ((index, item) in items.withIndex()) {
                val itemBinding = ItemDailyFocusBinding.inflate(layoutInflater, binding.layoutDailyIntentItems, true)

                itemBinding.tvFocusText.text = item.text
                if (item.isCompleted) {
                    itemBinding.tvFocusIcon.text = "✓"
                    itemBinding.tvFocusText.alpha = 0.45f
                    itemBinding.tvFocusText.paintFlags = itemBinding.tvFocusText.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                    itemBinding.btnFocusDone.text = getString(R.string.daily_intent_reset)
                } else {
                    itemBinding.tvFocusIcon.text = "•"
                    itemBinding.tvFocusText.alpha = 1.0f
                    itemBinding.tvFocusText.paintFlags = itemBinding.tvFocusText.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
                    itemBinding.btnFocusDone.text = getString(R.string.daily_intent_done)
                }

                // Tapping any item opens the multi-focus dialog (with option to add up to 3)
                itemBinding.rowDailyFocus.setOnClickListener {
                    showDailyIntentDialog()
                }

                // Long-pressing gives a quick item menu
                itemBinding.rowDailyFocus.setOnLongClickListener {
                    vibrateTick()
                    showSingleFocusActionMenu(index, item)
                    true
                }

                // Check button toggles completion with haptic feedback
                itemBinding.btnFocusDone.setOnClickListener {
                    vibrateTick()
                    val nowDone = prefs.toggleDailyFocusItem(index)
                    renderDailyIntent()
                    val msg = if (nowDone) getString(R.string.daily_intent_completed) else "Focus reset for today."
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun showDailyIntentDialog() {
        val dialog = Dialog(this)
        val dialogBinding = DialogDailyIntentBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout(
            ScreenUtils.getDialogWidth(this, 520),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

        val currentItems = prefs.getDailyFocusItems().toMutableList()

        fun updateDialogRows() {
            val count = when {
                dialogBinding.layoutIntentRow3.isVisible -> 3
                dialogBinding.layoutIntentRow2.isVisible -> 2
                else -> 1
            }

            dialogBinding.btnRemoveIntent1.isVisible = (count > 1)
            dialogBinding.btnRemoveIntent2.isVisible = (count >= 2)
            dialogBinding.btnRemoveIntent3.isVisible = (count == 3)

            if (count < 3) {
                dialogBinding.btnAddFocusItem.isVisible = true
                dialogBinding.btnAddFocusItem.text = getString(R.string.daily_intent_add_more, count)
            } else {
                dialogBinding.btnAddFocusItem.isVisible = false
            }

            val hasAnyText = dialogBinding.etDailyIntent1.text.isNotBlank() ||
                    dialogBinding.etDailyIntent2.text.isNotBlank() ||
                    dialogBinding.etDailyIntent3.text.isNotBlank()
            dialogBinding.btnClearDailyIntent.isVisible = hasAnyText || currentItems.isNotEmpty()
        }

        // Prepopulate fields
        if (currentItems.isNotEmpty()) {
            dialogBinding.etDailyIntent1.setText(currentItems[0].text)
            if (currentItems.size >= 2) {
                dialogBinding.layoutIntentRow2.isVisible = true
                dialogBinding.etDailyIntent2.setText(currentItems[1].text)
            } else {
                dialogBinding.layoutIntentRow2.isVisible = false
            }
            if (currentItems.size >= 3) {
                dialogBinding.layoutIntentRow3.isVisible = true
                dialogBinding.etDailyIntent3.setText(currentItems[2].text)
            } else {
                dialogBinding.layoutIntentRow3.isVisible = false
            }
        } else {
            dialogBinding.etDailyIntent1.setText("")
            dialogBinding.layoutIntentRow2.isVisible = false
            dialogBinding.layoutIntentRow3.isVisible = false
        }

        updateDialogRows()

        // "+ Add another focus (X/3)" button
        dialogBinding.btnAddFocusItem.setOnClickListener {
            vibrateTick()
            if (!dialogBinding.layoutIntentRow2.isVisible) {
                dialogBinding.layoutIntentRow2.isVisible = true
                updateDialogRows()
                dialogBinding.etDailyIntent2.requestFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(dialogBinding.etDailyIntent2, InputMethodManager.SHOW_IMPLICIT)
            } else if (!dialogBinding.layoutIntentRow3.isVisible) {
                dialogBinding.layoutIntentRow3.isVisible = true
                updateDialogRows()
                dialogBinding.etDailyIntent3.requestFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(dialogBinding.etDailyIntent3, InputMethodManager.SHOW_IMPLICIT)
            }
        }

        // Remove button 1
        dialogBinding.btnRemoveIntent1.setOnClickListener {
            vibrateTick()
            if (dialogBinding.layoutIntentRow2.isVisible && dialogBinding.layoutIntentRow3.isVisible) {
                dialogBinding.etDailyIntent1.setText(dialogBinding.etDailyIntent2.text)
                dialogBinding.etDailyIntent2.setText(dialogBinding.etDailyIntent3.text)
                dialogBinding.etDailyIntent3.setText("")
                dialogBinding.layoutIntentRow3.isVisible = false
            } else if (dialogBinding.layoutIntentRow2.isVisible) {
                dialogBinding.etDailyIntent1.setText(dialogBinding.etDailyIntent2.text)
                dialogBinding.etDailyIntent2.setText("")
                dialogBinding.layoutIntentRow2.isVisible = false
            } else {
                dialogBinding.etDailyIntent1.setText("")
            }
            updateDialogRows()
        }

        // Remove button 2
        dialogBinding.btnRemoveIntent2.setOnClickListener {
            vibrateTick()
            if (dialogBinding.layoutIntentRow3.isVisible) {
                dialogBinding.etDailyIntent2.setText(dialogBinding.etDailyIntent3.text)
                dialogBinding.etDailyIntent3.setText("")
                dialogBinding.layoutIntentRow3.isVisible = false
            } else {
                dialogBinding.etDailyIntent2.setText("")
                dialogBinding.layoutIntentRow2.isVisible = false
            }
            updateDialogRows()
        }

        // Remove button 3
        dialogBinding.btnRemoveIntent3.setOnClickListener {
            vibrateTick()
            dialogBinding.etDailyIntent3.setText("")
            dialogBinding.layoutIntentRow3.isVisible = false
            updateDialogRows()
        }

        // Clear All
        dialogBinding.btnClearDailyIntent.setOnClickListener {
            vibrateTick()
            prefs.clearDailyFocusItems()
            renderDailyIntent()
            dialog.dismiss()
            Toast.makeText(this, "All focus items cleared.", Toast.LENGTH_SHORT).show()
        }

        // Cancel
        dialogBinding.btnCancelDailyIntent.setOnClickListener {
            dialog.dismiss()
        }

        // Save
        dialogBinding.btnSaveDailyIntent.setOnClickListener {
            val t1 = dialogBinding.etDailyIntent1.text.toString().trim()
            val t2 = if (dialogBinding.layoutIntentRow2.isVisible) dialogBinding.etDailyIntent2.text.toString().trim() else ""
            val t3 = if (dialogBinding.layoutIntentRow3.isVisible) dialogBinding.etDailyIntent3.text.toString().trim() else ""

            val updatedList = mutableListOf<DailyFocusItem>()
            for (text in listOf(t1, t2, t3)) {
                if (text.isNotBlank()) {
                    val prevMatch = currentItems.firstOrNull { it.text.equals(text, ignoreCase = true) }
                    updatedList.add(DailyFocusItem(text = text, isCompleted = prevMatch?.isCompleted ?: false))
                }
            }

            prefs.saveDailyFocusItems(updatedList)
            renderDailyIntent()
            dialog.dismiss()
        }

        activeDialog = dialog
        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)

        // Focus appropriate field smoothly
        dialogBinding.etDailyIntent1.postDelayed({
            val target = when {
                dialogBinding.etDailyIntent1.text.isBlank() -> dialogBinding.etDailyIntent1
                dialogBinding.layoutIntentRow2.isVisible && dialogBinding.etDailyIntent2.text.isBlank() -> dialogBinding.etDailyIntent2
                dialogBinding.layoutIntentRow3.isVisible && dialogBinding.etDailyIntent3.text.isBlank() -> dialogBinding.etDailyIntent3
                else -> dialogBinding.etDailyIntent1
            }
            target.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT)
        }, 100)
    }

    private fun showSingleFocusActionMenu(index: Int, item: DailyFocusItem) {
        val options = arrayOf(
            getString(R.string.daily_intent_action_edit),
            if (item.isCompleted) "Mark as incomplete" else getString(R.string.daily_intent_done),
            getString(R.string.daily_intent_delete_item),
            getString(R.string.daily_intent_clear_all)
        )

        val menuDialog = AlertDialog.Builder(this)
            .setTitle(item.text)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showDailyIntentDialog()
                    1 -> {
                        prefs.toggleDailyFocusItem(index)
                        renderDailyIntent()
                    }
                    2 -> {
                        prefs.deleteDailyFocusItem(index)
                        renderDailyIntent()
                        Toast.makeText(this, "Focus item deleted.", Toast.LENGTH_SHORT).show()
                    }
                    3 -> {
                        prefs.clearDailyFocusItems()
                        renderDailyIntent()
                        Toast.makeText(this, "All focus items cleared.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .create()
        InsetsUtils.showDialogPreservingStatusBar(menuDialog, prefs.hideStatusBar)
    }

    // =========================================================================
    // LIVE DAILY SCREEN-TIME GLANCE
    // =========================================================================

    private fun setupScreenTimeGlance() {
        binding.tvScreenTimeGlance.setOnClickListener {
            if (!UsageHelper.hasUsagePermission(this)) {
                Toast.makeText(this, R.string.screen_time_permission_toast, Toast.LENGTH_LONG).show()
                UsageHelper.openUsageAccessSettings(this)
            } else {
                renderScreenTimeGlance(force = true)
                val currentText = binding.tvScreenTimeGlance.text.toString()
                Toast.makeText(this, currentText, Toast.LENGTH_SHORT).show()
            }
        }
        renderScreenTimeGlance(force = true)
    }

    private fun renderScreenTimeGlance(force: Boolean = false) {
        lastAppliedShowScreenTime = prefs.showScreenTimeGlance

        if (!prefs.showScreenTimeGlance) {
            binding.tvScreenTimeGlance.isVisible = false
            return
        }
        binding.tvScreenTimeGlance.isVisible = true

        if (!UsageHelper.hasUsagePermission(this)) {
            val prompt = getString(R.string.screen_time_tap_enable)
            if (binding.tvScreenTimeGlance.text != prompt) {
                binding.tvScreenTimeGlance.text = prompt
            }
            return
        }

        val now = System.currentTimeMillis()
        if (!force && (now - lastScreenTimeQueryTime < 60_000L)) {
            // Soft debounce prevents redundant UsageStats IPC calls across rapid app switching
            return
        }
        lastScreenTimeQueryTime = now

        // Query UsageStats off the main thread to ensure 0 frame drops
        appRepo.executeInBackground {
            val minutes = UsageHelper.getTotalScreenTimeTodayMinutes(this@MainActivity)
            val formatted = UsageHelper.formatScreenTime(minutes)
            runOnUiThread {
                if (!isFinishing && !isDestroyed && prefs.showScreenTimeGlance) {
                    if (binding.tvScreenTimeGlance.text != formatted) {
                        binding.tvScreenTimeGlance.text = formatted
                    }
                }
            }
        }
    }

    /**
     * Renders 0 to 10 home screen app slots vertically centered.
     */
    private fun renderHomeSlots() {
        lastAppliedSlotCount = prefs.homeSlotsCount
        lastAppliedTextSize = prefs.textSize
        lastAppliedAlignment = prefs.appAlignment
        val container = binding.slotsContainer
        val slotCount = prefs.homeSlotsCount
        if (slotCount == 0) {
            container.removeAllViews()
            return
        }

        val slotGravity = when (prefs.appAlignment) {
            Prefs.ALIGNMENT_CENTER -> Gravity.CENTER
            Prefs.ALIGNMENT_RIGHT -> Gravity.END or Gravity.CENTER_VERTICAL
            else -> Gravity.START or Gravity.CENTER_VERTICAL
        }

        // Reuse existing views to eliminate view inflation churn on every onResume
        while (container.childCount > slotCount) {
            container.removeViewAt(container.childCount - 1)
        }
        val inflater = LayoutInflater.from(this)
        while (container.childCount < slotCount) {
            val slotBinding = ItemHomeSlotBinding.inflate(inflater, container, false)
            container.addView(slotBinding.root)
        }

        for (i in 0 until slotCount) {
            val slotRoot = container.getChildAt(i)
            val tvSlotName = slotRoot.findViewById<TextView>(R.id.tvSlotName) ?: continue
            val assignedKey = prefs.getHomeSlot(i)
            val assignedApp = appRepo.findApp(assignedKey)

            tvSlotName.gravity = slotGravity

            if (assignedApp != null) {
                tvSlotName.text = assignedApp.label
                tvSlotName.alpha = 1.0f
                tvSlotName.setOnClickListener {
                    launchApp(assignedApp)
                }
                tvSlotName.setOnLongClickListener {
                    vibrateTick()
                    showAppActionsDialog(assignedApp, homeSlotIndex = i)
                    true
                }
            } else if (!assignedKey.isNullOrBlank()) {
                // If assigned app is not yet resolved, show its saved custom name or last known label
                val savedCustom = prefs.getCustomAppName(assignedKey)
                val fallbackText = savedCustom ?: assignedKey.substringAfterLast('.').substringAfter('/')
                tvSlotName.text = fallbackText
                tvSlotName.alpha = 1.0f
                tvSlotName.setOnClickListener {
                    val pkg = assignedKey.substringBefore('/')
                    val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
                    if (launchIntent != null) startActivity(launchIntent)
                    else openSlotReassignPicker(i)
                }
                tvSlotName.setOnLongClickListener {
                    vibrateTick()
                    openSlotReassignPicker(i)
                    true
                }
            } else {
                tvSlotName.text = getString(R.string.slot_empty)
                tvSlotName.alpha = 0.4f
                tvSlotName.setOnClickListener {
                    openSlotReassignPicker(i)
                }
                tvSlotName.setOnLongClickListener {
                    vibrateTick()
                    openSlotReassignPicker(i)
                    true
                }
            }
        }

        slotsNeedResize = true
        applySlotSizing()
    }

    /**
     * AppRepository listener callback. Delivers loaded apps off the main thread.
     */
    override fun onAppsLoaded(apps: List<AppModel>) {
        if (!isForeground && lastAppliedSlotCount != -1) {
            needsAppsRefreshOnResume = true
            return
        }
        val hiddenKeys = prefs.hiddenPackages
        val visibleApps = apps.filterNot { hiddenKeys.contains(it.componentKey) }

        drawerAdapter.submitList(visibleApps, binding.etSearch.text?.toString().orEmpty())
        renderHomeSlots()
    }

    private fun setupWidgetsSection() {
        widgetShelfController = WidgetShelfController(
            activity = this,
            prefs = prefs,
            appRepo = appRepo,
            widgetsListContainer = binding.widgetsListContainer,
            tvEmptyWidgets = binding.tvEmptyWidgets,
            btnEditWidgets = binding.btnEditWidgets,
            bindLauncher = widgetBindLauncher,
            onDialogChanged = { dialog -> activeDialog = dialog }
        )

        binding.btnCloseWidgets.setOnClickListener {
            closeWidgetsSection()
        }
        binding.btnEditWidgets.setOnClickListener {
            widgetShelfController.toggleEditMode()
        }
        binding.btnAddWidget.setOnClickListener {
            widgetShelfController.openWidgetPicker()
        }

        widgetShelfController.renderWidgets()
    }

    fun openWidgetsSection() {
        if (!prefs.isWidgetsSectionEnabled || binding.widgetsContainer.isVisible) return

        widgetSlideSign = if (prefs.widgetSwipeDirection == Prefs.WIDGET_SWIPE_LEFT) 1f else -1f
        val rootW = binding.rootLayout.width.takeIf { it > 0 }?.toFloat()
            ?: resources.displayMetrics.widthPixels.toFloat()
        prepareWidgetsForTransition(widgetSlideSign * rootW)
        settleWidgets(open = true, slideSign = widgetSlideSign)
    }

    fun closeWidgetsSection() {
        if (!binding.widgetsContainer.isVisible) return
        settleWidgets(open = false, slideSign = widgetSlideSign)
    }

    fun openDrawer() {
        if (binding.drawerContainer.isVisible) return

        val rootH = binding.rootLayout.height.takeIf { it > 0 }?.toFloat()
            ?: resources.displayMetrics.heightPixels.toFloat()
        prepareDrawerForTransition(rootH)
        settleDrawer(open = true)
    }

    fun closeDrawer() {
        if (!binding.drawerContainer.isVisible) return
        settleDrawer(open = false)
    }

    override fun onDestroy() {
        super.onDestroy()
        recycleVelocityTracker()
        inAppUpdateHelper?.onDestroy()
        inAppUpdateHelper = null
        deferredResumeRunnable?.let { binding.rootLayout.removeCallbacks(it) }
        deferredResumeRunnable = null
        activeDialog?.dismiss()
        activeDialog = null
        appRepo.onStop(this)
        mindfulTimer?.cancel()
        mindfulTimer = null
        try {
            unregisterReceiver(duolingoReceiver)
        } catch (e: Exception) {
            // Ignored
        }
        try {
            unregisterReceiver(timeDateReceiver)
        } catch (e: Exception) {
            // Ignored
        }
        unregisterCalendarObserver()
    }

    private var mindfulTimer: CountDownTimer? = null

    fun launchApp(app: AppModel) {
        if (isLaunchingApp) return

        // 1. App Screen-Time Limit Check (off main UI thread so UsageEvents IPC never stalls launch frame)
        val limitMinutes = prefs.getAppScreenTimeLimit(app.packageName)
        if (limitMinutes > 0 && app.packageName != packageName && UsageHelper.hasUsagePermission(this)) {
            if (!prefs.isAppSnoozed(app.packageName)) {
                isLaunchingApp = true
                appRepo.executeInBackground {
                    val usedMillis = UsageHelper.getTodayUsageMillis(this@MainActivity, app.packageName)
                    runOnUiThread {
                        isLaunchingApp = false
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (usedMillis >= limitMinutes * 60_000L) {
                            val usedMinutes = (usedMillis / 60_000L).toInt().coerceAtLeast(limitMinutes)
                            showGentleLockoutDialog(app, usedMinutes, limitMinutes)
                        } else {
                            proceedAfterLimitCheck(app)
                        }
                    }
                }
                return
            }
        }

        proceedAfterLimitCheck(app)
    }

    private fun proceedAfterLimitCheck(app: AppModel) {
        // 2. Mindful Delay Check (if configured by user)
        if (prefs.isMindfulApp(app.packageName)) {
            showMindfulDelayDialog(app)
            return
        }

        executeLaunch(app)
    }

    private fun showGentleLockoutDialog(app: AppModel, usedMinutes: Int, limitMinutes: Int) {
        if (activeDialog?.isShowing == true) return

        val dialog = Dialog(this)
        val dialogBinding = DialogGentleLockoutBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)
        AppLimitDialogHelper.configureFullscreenDialog(dialog)
        ScreenUtils.applyResponsiveMaxWidth(dialogBinding.centerLockoutContainer, 520)
        ScreenUtils.applyResponsiveMaxWidth(dialogBinding.bottomControlsContainer, 520)
        AppLimitDialogHelper.applyBottomSystemBarInsets(dialogBinding.bottomControlsContainer)
        AppLimitDialogHelper.attachBreathingGuidance(dialogBinding.breathingBackdrop, dialogBinding.tvBreathPhase)

        dialogBinding.tvLockoutMessage.text =
            "You've reached your ${limitMinutes}m daily limit for ${app.label} (${usedMinutes}m used today).\nTake a slow breath, relax, and recharge."

        val cooldownHandle = AppLimitDialogHelper.bindEmergencySnoozeButton(
            context = this,
            pkg = app.packageName,
            appLabel = app.label,
            btnSnooze = dialogBinding.btnSnoozeEmergency,
            progressCooldown = dialogBinding.progressEmergencyCooldown,
            onTickHaptic = { vibrateTick() },
            onBeforeLaunchSnoozed = {
                dialog.dismiss()
                executeLaunch(app)
            }
        )

        dialogBinding.btnStepAway.setOnClickListener {
            cooldownHandle.cancel()
            Toast.makeText(this, "Good choice stepping away", Toast.LENGTH_SHORT).show()
            dialogBinding.root.animate()
                .alpha(0f)
                .setDuration(180)
                .withEndAction {
                    if (dialog.isShowing) dialog.dismiss()
                }
                .start()
        }

        dialog.setOnDismissListener {
            cooldownHandle.cancel()
            if (activeDialog == dialog) {
                activeDialog = null
            }
        }

        activeDialog = dialog
        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
        AppLimitDialogHelper.animateFullscreenEntrance(
            dialogBinding.root,
            dialogBinding.centerLockoutContainer,
            dialogBinding.bottomControlsContainer
        )
    }

    private fun executeLaunch(app: AppModel) {
        if (prefs.getAppScreenTimeLimit(app.packageName) > 0) {
            AppLimitMonitorService.onAppLaunchedFromLauncher(this, app.packageName)
        }
        val launcherApps = getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
        try {
            launcherApps.startMainActivity(app.componentName, app.userHandle, null, null)
        } catch (e: Exception) {
            try {
                val intent = packageManager.getLaunchIntentForPackage(app.packageName)
                if (intent != null) {
                    startActivity(intent)
                } else {
                    Toast.makeText(this, "Cannot launch app", Toast.LENGTH_SHORT).show()
                }
            } catch (e2: Exception) {
                Toast.makeText(this, "Launch error", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showMindfulDelayDialog(app: AppModel) {
        if (activeDialog?.isShowing == true) return
        mindfulTimer?.cancel()

        val dialog = Dialog(this)
        val dialogBinding = DialogMindfulDelayBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)
        AppLimitDialogHelper.configureFullscreenDialog(dialog)
        ScreenUtils.applyResponsiveMaxWidth(dialogBinding.centerPromptContainer, 520)
        ScreenUtils.applyResponsiveMaxWidth(dialogBinding.bottomControlsContainer, 520)
        AppLimitDialogHelper.applyBottomSystemBarInsets(dialogBinding.bottomControlsContainer)

        fun crossfadeText(
            view: TextView,
            newText: String,
            targetAlpha: Float = 1f,
            newSizeSp: Float? = null
        ) {
            if (view.text == newText && (newSizeSp == null)) return
            view.animate()
                .alpha(0f)
                .setDuration(200)
                .withEndAction {
                    if (newSizeSp != null) {
                        view.textSize = newSizeSp
                    }
                    view.text = newText
                    view.animate()
                        .alpha(targetAlpha)
                        .setDuration(260)
                        .start()
                }
                .start()
        }

        val secondsTotal = prefs.mindfulDelaySeconds
        var inCountdownPhase = false

        // Phase 1: Guided deep breath & release with only one button ("Step Back")
        dialogBinding.tvBreathPhase.text = "Breathe in slowly"
        dialogBinding.tvMindfulCountdown.textSize = 34f
        dialogBinding.tvMindfulCountdown.text = "Inhale"
        dialogBinding.tvMindfulTitle.text = "Take a deep breath"
        dialogBinding.tvMindfulMessage.text = "Breathe in deeply before opening ${app.label}."
        dialogBinding.btnCancelMindful.text = "Step Back"
        dialogBinding.btnContinueMindful.isVisible = false
        dialogBinding.btnContinueMindful.isEnabled = false

        dialogBinding.breathingBackdrop.onBreathPhaseChanged = { isInhaling ->
            if (!inCountdownPhase) {
                if (!isInhaling) {
                    vibrateTick()
                    crossfadeText(dialogBinding.tvBreathPhase, "Release and relax", 0.75f)
                    crossfadeText(dialogBinding.tvMindfulCountdown, "Exhale", 1.0f, 34f)
                    crossfadeText(dialogBinding.tvMindfulTitle, "Release slowly", 1.0f)
                    crossfadeText(dialogBinding.tvMindfulMessage, "Let the breath out and stay present.", 0.85f)
                }
            } else {
                val cue = if (isInhaling) "Breathe in slowly" else "Breathe out and relax"
                crossfadeText(dialogBinding.tvBreathPhase, cue, 0.75f)
            }
        }

        dialogBinding.breathingBackdrop.onFirstCycleCompleted = {
            if (dialog.isShowing && !inCountdownPhase) {
                inCountdownPhase = true
                vibrateTick()

                // Phase 2: Reveal open timer after user takes & releases a full breath
                crossfadeText(dialogBinding.tvMindfulTitle, "Still intentional?", 1.0f)
                crossfadeText(
                    dialogBinding.tvMindfulMessage,
                    "You're about to open ${app.label}.\nTap Step Back if this was just a reflex.",
                    0.85f
                )
                crossfadeText(dialogBinding.tvMindfulCountdown, secondsTotal.toString(), 1.0f, 52f)

                val density = resources.displayMetrics.density
                dialogBinding.btnContinueMindful.text = "Continue in ${secondsTotal}s"
                dialogBinding.btnContinueMindful.isEnabled = false
                dialogBinding.btnContinueMindful.alpha = 0f
                dialogBinding.btnContinueMindful.translationY = 10f * density
                dialogBinding.btnContinueMindful.isVisible = true
                dialogBinding.btnContinueMindful.animate()
                    .alpha(0.45f)
                    .translationY(0f)
                    .setDuration(280)
                    .start()

                mindfulTimer = object : CountDownTimer(secondsTotal * 1000L, 1000L) {
                    override fun onTick(millisUntilFinished: Long) {
                        val secondsRemaining = ((millisUntilFinished + 500L) / 1000L).toInt()
                        if (secondsRemaining in 1 until secondsTotal) {
                            dialogBinding.tvMindfulCountdown.animate().cancel()
                            dialogBinding.tvMindfulCountdown.textSize = 52f
                            dialogBinding.tvMindfulCountdown.text = secondsRemaining.toString()
                            dialogBinding.tvMindfulCountdown.alpha = 0.6f
                            dialogBinding.tvMindfulCountdown.scaleX = 1.08f
                            dialogBinding.tvMindfulCountdown.scaleY = 1.08f
                            dialogBinding.tvMindfulCountdown.animate()
                                .alpha(1f)
                                .scaleX(1f)
                                .scaleY(1f)
                                .setDuration(240)
                                .start()
                            dialogBinding.btnContinueMindful.text = "Continue in ${secondsRemaining}s"
                            vibrateTick()
                        }
                    }

                    override fun onFinish() {
                        crossfadeText(dialogBinding.tvMindfulCountdown, "Ready", 0.9f, 32f)
                        dialogBinding.btnContinueMindful.text = "Open ${app.label}"
                        dialogBinding.btnContinueMindful.isEnabled = true
                        dialogBinding.btnContinueMindful.setTextColor(getThemeColor(R.attr.primaryTextColor))
                        dialogBinding.btnContinueMindful.animate()
                            .alpha(1.0f)
                            .scaleX(1.05f)
                            .scaleY(1.05f)
                            .setDuration(180)
                            .withEndAction {
                                dialogBinding.btnContinueMindful.animate()
                                    .scaleX(1f)
                                    .scaleY(1f)
                                    .setDuration(120)
                                    .start()
                            }
                            .start()
                        dialogBinding.btnContinueMindful.setOnClickListener {
                            dialog.dismiss()
                            executeLaunch(app)
                        }
                    }
                }.start()
            }
        }

        dialogBinding.btnCancelMindful.setOnClickListener {
            mindfulTimer?.cancel()
            dialogBinding.breathingBackdrop.onBreathPhaseChanged = null
            dialogBinding.breathingBackdrop.onFirstCycleCompleted = null
            Toast.makeText(this, "Stepped back", Toast.LENGTH_SHORT).show()
            dialogBinding.root.animate()
                .alpha(0f)
                .setDuration(180)
                .withEndAction {
                    if (dialog.isShowing) dialog.dismiss()
                }
                .start()
        }

        dialog.setOnDismissListener {
            mindfulTimer?.cancel()
            mindfulTimer = null
            dialogBinding.breathingBackdrop.onBreathPhaseChanged = null
            dialogBinding.breathingBackdrop.onFirstCycleCompleted = null
            if (activeDialog == dialog) {
                activeDialog = null
            }
        }

        activeDialog = dialog
        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
        AppLimitDialogHelper.animateFullscreenEntrance(
            dialogBinding.root,
            dialogBinding.centerPromptContainer,
            dialogBinding.bottomControlsContainer
        )
    }

    fun showProShowcaseDialog(reason: String? = null) {
        if (activeDialog?.isShowing == true) return

        val dialog = Dialog(this)
        val dialogBinding = DialogShokiProBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout(
            ScreenUtils.getDialogWidth(this, 540),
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
                renderHomeSlots()
                updateTextSizes()
                renderDuolingoWidget()
                loadTodayCalendarEvents(force = true)
                Toast.makeText(this@MainActivity, "Welcome to Shoki Pro", Toast.LENGTH_LONG).show()
            }

            override fun onPurchaseFailed(errorMessage: String) {
                Toast.makeText(this@MainActivity, errorMessage, Toast.LENGTH_SHORT).show()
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
                renderHomeSlots()
                updateTextSizes()
                renderDuolingoWidget()
                loadTodayCalendarEvents(force = true)
                if (isPro) {
                    Toast.makeText(this, "Pro purchase restored", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "No active subscription found for this Google account.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        dialog.setOnDismissListener {
            billing.setCallback(null)
            if (activeDialog == dialog) {
                activeDialog = null
            }
        }

        dialogBinding.btnCloseProDialog.setOnClickListener {
            dialog.dismiss()
        }

        activeDialog = dialog
        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
    }

    private fun handleCustomShortcut(shortcutKey: String?) {
        if (shortcutKey.isNullOrBlank()) return
        val app = appRepo.findApp(shortcutKey)
        if (app != null) {
            launchApp(app)
        }
    }

    /**
     * Swipe down to expand the notification shade without using Accessibility Services.
     * Falls back to temporarily revealing the status bar if OS/OEM blocks shade reflection.
     */
    private fun handleSwipeDownNotifications() {
        try {
            val statusBarService = getSystemService("statusbar")
            val statusBarManagerClass = Class.forName("android.app.StatusBarManager")
            val expandNotifications: Method = statusBarManagerClass.getMethod("expandNotificationsPanel")
            expandNotifications.invoke(statusBarService)
        } catch (e: Exception) {
            if (prefs.hideStatusBar) {
                InsetsUtils.temporarilyRevealStatusBar(window) { prefs.hideStatusBar }
            }
            Toast.makeText(this, "Swipe down from the top edge for notifications", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Long-press menu on an app in the drawer or on home screen:
     * Rename, Hide, App info, Uninstall, and home slot controls.
     */
    private fun showAppActionsDialog(app: AppModel, homeSlotIndex: Int? = null) {
        val dialog = Dialog(this)
        val dialogBinding = DialogAppActionsBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout(
            ScreenUtils.getDialogWidth(this, 460),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

        dialogBinding.tvActionAppTitle.text = app.label

        // 1. Rename
        dialogBinding.actionRename.setOnClickListener {
            dialog.dismiss()
            showRenameDialog(app)
        }

        // Home slot specific options
        if (homeSlotIndex != null) {
            dialogBinding.actionChangeSlot.isVisible = true
            dialogBinding.actionChangeSlot.setOnClickListener {
                dialog.dismiss()
                openSlotReassignPicker(homeSlotIndex)
            }

            dialogBinding.actionRemoveFromHome.isVisible = true
            dialogBinding.actionRemoveFromHome.setOnClickListener {
                dialog.dismiss()
                prefs.setHomeSlot(homeSlotIndex, null)
                renderHomeSlots()
                Toast.makeText(this, "Removed from Home", Toast.LENGTH_SHORT).show()
            }

            dialogBinding.actionHide.isVisible = false
        } else {
            dialogBinding.actionChangeSlot.isVisible = false
            dialogBinding.actionRemoveFromHome.isVisible = false
            dialogBinding.actionHide.isVisible = true
        }

        // 2. Hide from drawer
        dialogBinding.actionHide.setOnClickListener {
            dialog.dismiss()
            prefs.setAppHidden(app.componentKey, true)
            // Immediately update drawer & home screen without waiting for background thread
            val hiddenKeys = prefs.hiddenPackages
            val visibleApps = appRepo.getCachedApps().filterNot { hiddenKeys.contains(it.componentKey) }
            drawerAdapter.submitList(visibleApps, binding.etSearch.text?.toString().orEmpty())
            renderHomeSlots()
            appRepo.reloadAppsAsync()
            Toast.makeText(this, R.string.app_hidden_toast, Toast.LENGTH_SHORT).show()
        }

        // Daily Limit
        val currentLimit = prefs.getAppScreenTimeLimit(app.packageName)
        dialogBinding.actionSetLimit.isVisible = app.packageName != packageName
        dialogBinding.actionSetLimit.text = if (currentLimit > 0) {
            "Daily limit: ${currentLimit}m"
        } else {
            "Daily limit"
        }
        dialogBinding.actionSetLimit.setOnClickListener {
            dialog.dismiss()
            if (!prefs.isProUser) {
                showProShowcaseDialog("App Screen-Time Limits are a Shoki Pro feature.")
                return@setOnClickListener
            }
            if (!UsageHelper.hasUsagePermission(this)) {
                AppLimitDialogHelper.showUsageAccessPromptDialog(this)
                return@setOnClickListener
            }
            AppLimitDialogHelper.showSetAppLimitDialog(this, app) {
                renderHomeSlots()
            }
        }

        // 3. App Info
        dialogBinding.actionInfo.setOnClickListener {
            dialog.dismiss()
            try {
                val launcherApps = getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
                launcherApps.startAppDetailsActivity(app.componentName, app.userHandle, null, null)
            } catch (e: Exception) {
                try {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", app.packageName, null)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                } catch (e2: Exception) {
                    Toast.makeText(this, "Could not open App Info", Toast.LENGTH_SHORT).show()
                }
            }
        }

        // 4. Uninstall
        dialogBinding.actionUninstall.setOnClickListener {
            dialog.dismiss()
            try {
                val intent = Intent(Intent.ACTION_DELETE).apply {
                    data = Uri.parse("package:${app.packageName}")
                    putExtra(Intent.EXTRA_RETURN_RESULT, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            } catch (e: Exception) {
                try {
                    @Suppress("DEPRECATION")
                    val fallbackIntent = Intent(Intent.ACTION_UNINSTALL_PACKAGE).apply {
                        data = Uri.parse("package:${app.packageName}")
                        putExtra(Intent.EXTRA_RETURN_RESULT, true)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(fallbackIntent)
                } catch (e2: Exception) {
                    Toast.makeText(this, "Could not uninstall ${app.label}", Toast.LENGTH_SHORT).show()
                }
            }
        }

        activeDialog = dialog
        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
    }

    private fun showRenameDialog(app: AppModel) {
        val dialog = Dialog(this)
        val dialogBinding = DialogRenameBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout(
            ScreenUtils.getDialogWidth(this, 460),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)

        dialogBinding.etRename.setText(app.label)
        dialogBinding.etRename.setSelection(dialogBinding.etRename.text.length)
        dialogBinding.etRename.requestFocus()

        val saveAction = {
            val newName = dialogBinding.etRename.text.toString().trim()
            dialog.dismiss()
            val finalName = if (newName.isEmpty() || newName == app.originalLabel) null else newName
            appRepo.updateCustomLabel(app.componentKey, finalName)

            // Clear search so the newly renamed app is immediately visible in drawer
            binding.etSearch.text?.clear()

            // Synchronously update drawer adapter and home slots
            val hiddenKeys = prefs.hiddenPackages
            val visibleApps = appRepo.getCachedApps().filterNot { hiddenKeys.contains(it.componentKey) }
            drawerAdapter.submitList(visibleApps, "")
            renderHomeSlots()

            val msg = if (finalName != null) "Renamed to \"$finalName\"" else "Reset to default name"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        dialogBinding.btnResetRename.setOnClickListener {
            dialogBinding.etRename.setText(app.originalLabel)
            saveAction()
        }

        dialogBinding.btnCancelRename.setOnClickListener {
            dialog.dismiss()
        }

        dialogBinding.btnSaveRename.setOnClickListener {
            saveAction()
        }

        dialogBinding.etRename.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_DONE || (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)) {
                saveAction()
                true
            } else {
                false
            }
        }

        activeDialog = dialog
        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
    }

    private fun openSlotReassignPicker(slotIndex: Int) {
        val dialog = Dialog(this, android.R.style.Theme_NoTitleBar)
        val pickerBinding = DialogAppPickerBinding.inflate(layoutInflater)
        dialog.setContentView(pickerBinding.root)
        ScreenUtils.applyPickerDialogWindowSize(dialog, this)

        pickerBinding.tvPickerTitle.text = getString(R.string.reassign_slot) + " " + (slotIndex + 1)
        pickerBinding.btnClearOption.isVisible = true
        pickerBinding.btnClearOption.setOnClickListener {
            prefs.setHomeSlot(slotIndex, null)
            renderHomeSlots()
            dialog.dismiss()
        }

        val pickerAdapter = AppListAdapter(
            onAppClick = { chosenApp ->
                prefs.setHomeSlot(slotIndex, chosenApp.componentKey)
                renderHomeSlots()
                dialog.dismiss()
            }
        )

        pickerBinding.rvPickerApps.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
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

        activeDialog = dialog
        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
    }

    private fun vibrateTick() {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? android.os.VibratorManager
                vibratorManager?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(20, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(20)
            }
        } catch (e: Exception) {
            // Ignored
        }
    }

    private fun getThemeColor(attrId: Int): Int {
        val typedValue = android.util.TypedValue()
        theme.resolveAttribute(attrId, typedValue, true)
        return typedValue.data
    }
}

