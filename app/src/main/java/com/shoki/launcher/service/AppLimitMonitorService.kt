package com.shoki.launcher.service

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.shoki.launcher.MainActivity
import com.shoki.launcher.R
import com.shoki.launcher.data.Prefs
import com.shoki.launcher.data.UsageHelper
import com.shoki.launcher.databinding.DialogGentleLockoutBinding
import com.shoki.launcher.ui.AppLimitDialogHelper
import java.lang.ref.WeakReference

/**
 * Lightweight background guard service that enforces daily app screen-time limits
 * across every entry vector:
 * - Auto-closing an app immediately when its daily limit crosses mid-session
 * - Blocking launches from Notifications
 * - Blocking launches from the Recents overview
 * - Blocking launches from redirection / deep links inside other apps
 *
 * Battery & Privacy Architecture:
 * - Zero polling while the screen is OFF (pauses completely on ACTION_SCREEN_OFF).
 * - Uses O(1) incremental delta UsageEvents windows while screen is ON (~0.1ms per tick).
 * - Automatically stops itself whenever no app limits are configured.
 * - Zero INTERNET permission, works without Accessibility Service (preserving Google Pay / UPI).
 */
class AppLimitMonitorService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var monitorThread: HandlerThread
    private lateinit var monitorHandler: Handler
    private lateinit var prefs: Prefs
    private var windowManager: WindowManager? = null
    private var usageStatsManager: UsageStatsManager? = null
    private var powerManager: PowerManager? = null
    private var keyguardManager: KeyguardManager? = null

    @Volatile
    private var isServiceDestroyed = false
    @Volatile
    private var isScreenInteractive = true
    private var lastMonitorDate: String = ""
    private var lastEventTimestamp: Long = 0L
    private val lastEventHashes = HashSet<Int>()
    @Volatile
    private var trackedForegroundPkg: String? = null

    // Per-session usage cache so active countdown doesn't rescan full day repeatedly
    private var cachedUsagePkg: String? = null
    private var cachedUsageMillis: Long = 0L
    private var cachedUsageCheckedAt: Long = 0L

    private var notificationManager: NotificationManager? = null
    private val appLabelCache = HashMap<String, String>()
    private var lastNotificationKey: String = ""
    private var lastNotificationAtMs: Long = 0L

    // Active full-screen lockout overlay state (UI-thread owned, read safely across threads via @Volatile)
    private var overlayRoot: View? = null
    @Volatile
    private var activeOverlayPkg: String? = null
    @Volatile
    private var dismissOverlayOnHomeResume = false
    private var tvExitHintRef: TextView? = null
    private var cooldownHandle: AppLimitDialogHelper.CooldownHandle? = null
    private var stepAwayCheckRunnable: Runnable? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenInteractive = false
                    stopPolling()
                    // Keep Lockscreen clear while phone is locked
                    removeOverlay()
                }
                Intent.ACTION_SCREEN_ON -> {
                    val interactive = powerManager?.isInteractive != false
                    val locked = keyguardManager?.isKeyguardLocked == true
                    isScreenInteractive = interactive && !locked
                    if (isScreenInteractive) {
                        monitorHandler.post {
                            resyncForegroundFromRecentEvents()
                            scheduleNextPoll(200L)
                        }
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    isScreenInteractive = true
                    monitorHandler.post {
                        resyncForegroundFromRecentEvents()
                        scheduleNextPoll(200L)
                    }
                }
            }
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isScreenInteractive || isServiceDestroyed) return
            val nextDelay = evaluateCurrentForeground()
            if (isScreenInteractive && !isServiceDestroyed && nextDelay > 0L) {
                monitorHandler.postDelayed(this, nextDelay)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isServiceDestroyed = false
        instance = WeakReference(this)
        prefs = Prefs.getInstance(applicationContext)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        usageStatsManager = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

        monitorThread = HandlerThread("ShokiLimitMonitorThread", Process.THREAD_PRIORITY_BACKGROUND).apply {
            start()
        }
        monitorHandler = Handler(monitorThread.looper)

        isScreenInteractive = powerManager?.isInteractive ?: true
        lastMonitorDate = prefs.getTodayDateString()
        lastEventTimestamp = UsageHelper.getStartOfDayMillis()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }

        startForegroundMinimal()
        monitorHandler.post {
            resyncForegroundFromRecentEvents()
            if (isScreenInteractive && !isServiceDestroyed) {
                scheduleNextPoll(250L)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundMinimal()

        if (!prefs.hasConfiguredLimits() || !UsageHelper.hasUsagePermission(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_SYNC -> {
                monitorHandler.post {
                    cachedUsagePkg = null
                    resyncForegroundFromRecentEvents()
                    if (isScreenInteractive && !isServiceDestroyed) {
                        scheduleNextPoll(150L)
                    }
                }
            }
            ACTION_LAUNCHER_RESUMED -> {
                trackedForegroundPkg = packageName
                if (dismissOverlayOnHomeResume) {
                    removeOverlay()
                }
            }
            ACTION_APP_LAUNCHED -> {
                val pkg = intent.getStringExtra(EXTRA_PACKAGE_NAME)
                if (!pkg.isNullOrBlank()) {
                    monitorHandler.post {
                        trackedForegroundPkg = pkg
                        cachedUsagePkg = null
                        if (isScreenInteractive && !isServiceDestroyed) {
                            evaluateCurrentForeground()
                            scheduleNextPoll(computePollDelayMs())
                        }
                    }
                }
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        isServiceDestroyed = true
        stopPolling()
        removeOverlay()
        if (::monitorThread.isInitialized) {
            monitorThread.quitSafely()
        }
        super.onDestroy()
        try {
            unregisterReceiver(screenReceiver)
        } catch (e: Exception) {
            // Ignored
        }
        if (instance?.get() == this) {
            instance = null
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundMinimal() {
        createNotificationChannel()
        val notification = buildGuardNotification(
            title = "Shoki Timer Guard",
            text = "Monitoring daily app limits"
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        lastNotificationKey = "idle"
    }

    private fun buildGuardNotification(
        title: String,
        text: String,
        progressMax: Int = 0,
        progressCurrent: Int = 0
    ): Notification {
        val tapIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            tapIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_timer_minimal)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)

        if (progressMax > 0) {
            builder.setProgress(progressMax, progressCurrent.coerceIn(0, progressMax), false)
        }
        return builder.build()
    }

    private fun updateGuardNotificationIdle() {
        if (lastNotificationKey == "idle") return
        lastNotificationKey = "idle"
        lastNotificationAtMs = System.currentTimeMillis()
        try {
            notificationManager?.notify(
                NOTIFICATION_ID,
                buildGuardNotification(
                    title = "Shoki Timer Guard",
                    text = "Monitoring daily app limits"
                )
            )
        } catch (e: Exception) {
            // Ignored
        }
    }

    private fun updateGuardNotificationForTimedApp(
        pkg: String,
        usedMillis: Long,
        limitMinutes: Int,
        isSnoozed: Boolean
    ) {
        val now = System.currentTimeMillis()
        val limitMillis = limitMinutes * 60_000L
        val remainingMillis = (limitMillis - usedMillis).coerceAtLeast(0L)
        val minIntervalMs = when {
            isSnoozed || remainingMillis > 60_000L -> 15_000L
            remainingMillis > 10_000L -> 5_000L
            else -> 1_000L
        }
        val bucket = (usedMillis / minIntervalMs).toInt().coerceAtLeast(0)
        val key = "$pkg:$bucket:$limitMinutes:$isSnoozed"
        if (key == lastNotificationKey) return
        if (lastNotificationKey.startsWith("$pkg:") && (now - lastNotificationAtMs < minIntervalMs - 100L)) {
            return
        }
        lastNotificationKey = key
        lastNotificationAtMs = now

        val label = resolveAppLabel(pkg)
        val usedText = formatDurationCompact(usedMillis, includeSeconds = !isSnoozed && remainingMillis <= 60_000L)
        val limitText = "${limitMinutes}m"

        val title: String
        val text: String
        val progressMax: Int
        val progressCurrent: Int

        if (isSnoozed) {
            title = "$label • Snoozed (+5m)"
            text = "$usedText used today"
            progressMax = 0
            progressCurrent = 0
        } else {
            val remainingText = formatDurationCompact(remainingMillis, includeSeconds = remainingMillis <= 60_000L)
            title = "$label • $usedText / $limitText"
            text = if (remainingMillis > 0L) "$remainingText left today" else "Daily limit reached"
            progressMax = (limitMinutes * 60).coerceAtLeast(1)
            progressCurrent = (usedMillis / 1000L).toInt().coerceIn(0, progressMax)
        }

        try {
            notificationManager?.notify(
                NOTIFICATION_ID,
                buildGuardNotification(title, text, progressMax, progressCurrent)
            )
        } catch (e: Exception) {
            // Ignored
        }
    }

    private fun formatDurationCompact(millis: Long, includeSeconds: Boolean = true): String {
        val totalSecs = (millis / 1000L).coerceAtLeast(0L)
        val hours = totalSecs / 3600L
        val mins = (totalSecs % 3600L) / 60L
        val secs = totalSecs % 60L
        return when {
            hours > 0L -> "${hours}h ${mins}m"
            includeSeconds && mins > 0L -> "${mins}m ${secs}s"
            mins > 0L -> "${mins}m"
            includeSeconds -> "${secs}s"
            else -> "<1m"
        }
    }

    private fun createNotificationChannel() {
        val manager = notificationManager ?: (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            "App Timer Guard",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows active app usage timers and enforces daily app limits"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }
        manager.createNotificationChannel(channel)
    }

    private fun stopPolling() {
        if (::monitorHandler.isInitialized) {
            monitorHandler.removeCallbacks(pollRunnable)
        }
    }

    private fun scheduleNextPoll(delayMs: Long) {
        if (!::monitorHandler.isInitialized || isServiceDestroyed) return
        monitorHandler.removeCallbacks(pollRunnable)
        monitorHandler.postDelayed(pollRunnable, delayMs)
    }

    private fun computePollDelayMs(): Long {
        if (MainActivity.isForeground || trackedForegroundPkg == packageName) {
            return POLL_HOME_FOREGROUND_MS
        }
        val pkg = trackedForegroundPkg
        if (pkg != null && prefs.getAppScreenTimeLimit(pkg) > 0 && !prefs.isAppSnoozed(pkg)) {
            return POLL_ACTIVE_LIMITED_MS
        }
        return POLL_IDLE_OTHER_MS
    }

    /**
     * Scans recent UsageEvents up to now (capped to local midnight) to bootstrap exact foreground state
     * without missing currently active apps when the service starts or screen wakes.
     */
    private fun resyncForegroundFromRecentEvents() {
        if (!UsageHelper.hasUsagePermission(this)) return
        val usm = usageStatsManager ?: return

        val now = System.currentTimeMillis()
        val startOfDay = UsageHelper.getStartOfDayMillis()
        val lookbackStart = maxOf(startOfDay, now - 4 * 3600_000L)

        try {
            val events = usm.queryEvents(lookbackStart, now) ?: return
            val event = UsageEvents.Event()
            var latestTs = lookbackStart
            var latestResumed: String? = null

            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val ts = event.timeStamp
                val pkg = event.packageName ?: continue
                val type = event.eventType

                if (ts > latestTs) {
                    latestTs = ts
                    lastEventHashes.clear()
                }
                if (ts >= latestTs) {
                    lastEventHashes.add(eventHash(event))
                }

                when (type) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> {
                        if (!isTransientOverlayPackage(pkg)) {
                            latestResumed = pkg
                        }
                    }
                    UsageEvents.Event.SCREEN_NON_INTERACTIVE,
                    UsageEvents.Event.KEYGUARD_SHOWN,
                    UsageEvents.Event.DEVICE_SHUTDOWN -> {
                        latestResumed = null
                    }
                }
            }

            lastEventTimestamp = latestTs
            if (latestResumed != null) {
                trackedForegroundPkg = latestResumed
            } else if (MainActivity.isForeground) {
                trackedForegroundPkg = packageName
            }
        } catch (e: Exception) {
            // Defensive
        }
    }

    /**
     * O(1) incremental delta event polling (inspects only events since lastEventTimestamp).
     */
    private fun pollDeltaEvents() {
        val usm = usageStatsManager ?: return
        val now = System.currentTimeMillis()
        val startOfDay = UsageHelper.getStartOfDayMillis()
        val queryStart = lastEventTimestamp.coerceAtLeast(startOfDay)
        if (now <= queryStart) return

        try {
            val events = usm.queryEvents(queryStart, now) ?: return
            val event = UsageEvents.Event()

            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val ts = event.timeStamp
                if (ts < lastEventTimestamp) continue

                val hash = eventHash(event)
                if (ts == lastEventTimestamp && lastEventHashes.contains(hash)) {
                    continue
                }

                if (ts > lastEventTimestamp) {
                    lastEventTimestamp = ts
                    lastEventHashes.clear()
                }
                lastEventHashes.add(hash)

                val pkg = event.packageName ?: continue
                when (event.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> {
                        if (!isTransientOverlayPackage(pkg)) {
                            onPackageEnteredForeground(pkg)
                        }
                    }
                    UsageEvents.Event.SCREEN_NON_INTERACTIVE,
                    UsageEvents.Event.KEYGUARD_SHOWN,
                    UsageEvents.Event.DEVICE_SHUTDOWN -> {
                        trackedForegroundPkg = null
                        cachedUsagePkg = null
                    }
                }
            }
        } catch (e: Exception) {
            // Defensive
        }
    }

    private fun eventHash(event: UsageEvents.Event): Int {
        var result = event.packageName?.hashCode() ?: 0
        result = 31 * result + event.eventType
        result = 31 * result + (event.className?.hashCode() ?: 0)
        return result
    }

    private fun onPackageEnteredForeground(pkg: String) {
        if (pkg != trackedForegroundPkg) {
            trackedForegroundPkg = pkg
            cachedUsagePkg = null
        }

        val currentBlocked = activeOverlayPkg ?: return
        if (pkg != currentBlocked) {
            // Dismiss immediately if user tapped Step Away into Home, or switched to any other allowed app (e.g., via Recents/Notification)
            if (pkg != packageName || dismissOverlayOnHomeResume) {
                mainHandler.post { removeOverlay() }
            }
        }
    }

    private fun isTransientOverlayPackage(pkg: String): Boolean {
        return pkg == "android" ||
            pkg == "com.android.systemui" ||
            pkg == "com.google.android.permissioncontroller" ||
            pkg == "com.android.permissioncontroller" ||
            pkg == "com.google.android.packageinstaller" ||
            pkg == "com.android.packageinstaller"
    }

    private fun evaluateCurrentForeground(): Long {
        val today = prefs.getTodayDateString()
        if (today != lastMonitorDate) {
            // Midnight crossed: reset cached counters cleanly
            lastMonitorDate = today
            cachedUsagePkg = null
            lastEventTimestamp = UsageHelper.getStartOfDayMillis()
            lastEventHashes.clear()
            trackedForegroundPkg = null
            mainHandler.post { removeOverlay() }
            resyncForegroundFromRecentEvents()
        }

        val configuredLimits = prefs.getAllConfiguredLimits()
        if (configuredLimits.isEmpty() || !UsageHelper.hasUsagePermission(this)) {
            mainHandler.post {
                removeOverlay()
                stopSelf()
            }
            return 0L
        }

        if (powerManager?.isInteractive == false || keyguardManager?.isKeyguardLocked == true) {
            isScreenInteractive = false
            updateGuardNotificationIdle()
            return 0L
        }

        pollDeltaEvents()

        val activePkg = trackedForegroundPkg ?: run {
            updateGuardNotificationIdle()
            return computePollDelayMs()
        }
        if (activePkg == packageName || isTransientOverlayPackage(activePkg)) {
            if (activeOverlayPkg != null && dismissOverlayOnHomeResume) {
                mainHandler.post { removeOverlay() }
            }
            updateGuardNotificationIdle()
            return POLL_HOME_FOREGROUND_MS
        }

        val limitMinutes = configuredLimits[activePkg] ?: run {
            updateGuardNotificationIdle()
            return POLL_IDLE_OTHER_MS
        }
        if (limitMinutes <= 0) {
            updateGuardNotificationIdle()
            return POLL_IDLE_OTHER_MS
        }

        val now = System.currentTimeMillis()
        val limitMillis = limitMinutes * 60_000L

        // Fast local estimation while inside the same session; full UsageEvents verification on enter, every 30s, and near crossing
        val needExactQuery = cachedUsagePkg != activePkg ||
            (now - cachedUsageCheckedAt >= EXACT_USAGE_RESYNC_MS) ||
            (cachedUsageMillis + (now - cachedUsageCheckedAt) >= limitMillis - 2_000L)

        val usedMillis = if (needExactQuery) {
            val exact = UsageHelper.getTodayUsageMillis(this, activePkg)
            cachedUsagePkg = activePkg
            cachedUsageMillis = exact
            cachedUsageCheckedAt = now
            exact
        } else {
            cachedUsageMillis + (now - cachedUsageCheckedAt)
        }

        val isSnoozed = prefs.isAppSnoozed(activePkg)
        updateGuardNotificationForTimedApp(activePkg, usedMillis, limitMinutes, isSnoozed)

        if (isSnoozed) {
            if (activeOverlayPkg == activePkg) {
                mainHandler.post { removeOverlay() }
            }
            return POLL_ACTIVE_LIMITED_MS
        }

        // If our overlay is already blocking this package on screen, keep waiting cleanly
        if (activeOverlayPkg == activePkg && overlayRoot != null) {
            return POLL_LOCKOUT_OVERLAY_MS
        }

        if (usedMillis >= limitMillis) {
            mainHandler.post {
                if (!isServiceDestroyed && isScreenInteractive && activeOverlayPkg != activePkg) {
                    enforceLockout(activePkg, usedMillis, limitMinutes)
                }
            }
        }
        val remainingMillis = (limitMillis - usedMillis).coerceAtLeast(0L)
        return if (remainingMillis <= 15_000L) POLL_ACTIVE_IMMINENT_MS else POLL_ACTIVE_LIMITED_MS
    }

    private fun enforceLockout(pkg: String, usedMillis: Long, limitMinutes: Int) {
        val appLabel = resolveAppLabel(pkg)
        val usedMinutes = (usedMillis / 60_000L).toInt().coerceAtLeast(limitMinutes)

        // Pause Reels / YouTube Shorts / video audio cleanly
        silentlyPauseMediaAudio()

        if (UsageHelper.hasOverlayPermission(this)) {
            // Show immediate full-screen lockout overlay on top of the blocked app
            showLockoutOverlay(pkg, appLabel, usedMinutes, limitMinutes)
            // Also move the blocked app out of foreground behind the overlay so its timer stops running
            tryMoveBlockedAppToBackground(keepOverlayVisible = true)
        } else {
            // Fallback when overlay permission wasn't granted yet
            val lockoutIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
                putExtra(MainActivity.EXTRA_LOCKOUT_PACKAGE, pkg)
                putExtra(MainActivity.EXTRA_LOCKOUT_USED_MINUTES, usedMinutes)
                putExtra(MainActivity.EXTRA_LOCKOUT_LIMIT_MINUTES, limitMinutes)
            }
            try {
                startActivity(lockoutIntent)
            } catch (e: Exception) {
                // Blocked by background launch policy without overlay permission
            }
        }
    }

    private fun tryMoveBlockedAppToBackground(keepOverlayVisible: Boolean) {
        dismissOverlayOnHomeResume = !keepOverlayVisible
        try {
            val homeIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
            }
            startActivity(homeIntent)
        } catch (e: Exception) {
            // OEM background launch blocked — overlay still covers 100% of screen safely
        }
    }

    private fun showLockoutOverlay(pkg: String, appLabel: String, usedMinutes: Int, limitMinutes: Int) {
        removeOverlay()

        val wm = windowManager ?: return
        val themeResId = resolveOverlayThemeRes()
        val themedContext = ContextThemeWrapper(this, themeResId)

        val wrapper = object : FrameLayout(themedContext) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    performStepAway(pkg)
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }

        val contentBinding = DialogGentleLockoutBinding.inflate(LayoutInflater.from(themedContext), wrapper, true)

        tvExitHintRef = contentBinding.tvExitHint
        contentBinding.tvLockoutMessage.text =
            "You've reached your ${limitMinutes}m daily limit for $appLabel (${usedMinutes}m used today).\nTake a slow breath, relax, and recharge."

        AppLimitDialogHelper.applyBottomSystemBarInsets(contentBinding.bottomControlsContainer)
        AppLimitDialogHelper.attachBreathingGuidance(contentBinding.breathingBackdrop, contentBinding.tvBreathPhase)
        AppLimitDialogHelper.animateFullscreenEntrance(
            wrapper,
            contentBinding.centerLockoutContainer,
            contentBinding.bottomControlsContainer
        )

        cooldownHandle = AppLimitDialogHelper.bindEmergencySnoozeButton(
            context = this,
            pkg = pkg,
            appLabel = appLabel,
            btnSnooze = contentBinding.btnSnoozeEmergency,
            progressCooldown = contentBinding.progressEmergencyCooldown,
            onTickHaptic = { vibrateTick() },
            onBeforeLaunchSnoozed = {
                cachedUsagePkg = null
                removeOverlay()
                // Ensure blocked app returns to foreground if goHome() backgrounded it underneath
                if (MainActivity.isForeground || trackedForegroundPkg == packageName) {
                    try {
                        val relaunch = packageManager.getLaunchIntentForPackage(pkg)?.apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        if (relaunch != null) {
                            startActivity(relaunch)
                        }
                    } catch (e: Exception) {
                        // Ignored
                    }
                }
            }
        )

        contentBinding.btnStepAway.setOnClickListener {
            performStepAway(pkg)
        }

        val flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        try {
            wm.addView(wrapper, params)
            overlayRoot = wrapper
            activeOverlayPkg = pkg
            dismissOverlayOnHomeResume = false
        } catch (e: Exception) {
            overlayRoot = null
            activeOverlayPkg = null
        }
    }

    private fun performStepAway(blockedPkg: String) {
        Toast.makeText(applicationContext, "Good choice stepping away", Toast.LENGTH_SHORT).show()

        // If Home launcher is already foreground underneath the overlay, dismiss immediately
        if (MainActivity.isForeground || trackedForegroundPkg == packageName) {
            removeOverlay()
            return
        }

        dismissOverlayOnHomeResume = true
        try {
            val homeIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            startActivity(homeIntent)
        } catch (e: Exception) {
            // Fallback to generic HOME intent
            try {
                val genericHome = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(genericHome)
            } catch (e2: Exception) {
                // Handled below
            }
        }

        // Verify launcher resumed within 400ms; if aggressive OEM blocked background startActivity,
        // keep overlay covering the blocked app and reveal exit hint instead of exposing the blocked app.
        stepAwayCheckRunnable?.let { mainHandler.removeCallbacks(it) }
        val checkRunnable = Runnable {
            if (overlayRoot != null && activeOverlayPkg == blockedPkg) {
                monitorHandler.post {
                    pollDeltaEvents()
                    val shouldDismiss = MainActivity.isForeground ||
                        (trackedForegroundPkg != null && trackedForegroundPkg != blockedPkg)
                    mainHandler.post {
                        if (overlayRoot != null && activeOverlayPkg == blockedPkg) {
                            if (shouldDismiss) {
                                removeOverlay()
                            } else {
                                tvExitHintRef?.isVisible = true
                            }
                        }
                    }
                }
            }
        }
        stepAwayCheckRunnable = checkRunnable
        mainHandler.postDelayed(checkRunnable, 400L)
    }

    private fun removeOverlay() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { removeOverlay() }
            return
        }
        cooldownHandle?.cancel()
        cooldownHandle = null
        stepAwayCheckRunnable?.let { mainHandler.removeCallbacks(it) }
        stepAwayCheckRunnable = null
        tvExitHintRef = null

        val view = overlayRoot ?: return
        overlayRoot = null
        activeOverlayPkg = null
        dismissOverlayOnHomeResume = false

        try {
            windowManager?.removeViewImmediate(view)
        } catch (e: Exception) {
            try {
                windowManager?.removeView(view)
            } catch (e2: Exception) {
                // Ignored
            }
        }
    }

    private fun resolveOverlayThemeRes(): Int {
        val themeKey = if (!prefs.isProUser) Prefs.THEME_DARK else prefs.theme
        return when (themeKey) {
            Prefs.THEME_SEPIA -> R.style.Theme_Shoki_Sepia
            Prefs.THEME_FOREST -> R.style.Theme_Shoki_Forest
            Prefs.THEME_CHARCOAL -> R.style.Theme_Shoki_Charcoal
            Prefs.THEME_CYBER -> R.style.Theme_Shoki_Cyber
            Prefs.THEME_LIGHT -> R.style.Theme_Shoki_Light
            else -> R.style.Theme_Shoki_Dark
        }
    }

    private fun resolveAppLabel(pkg: String): String {
        appLabelCache[pkg]?.let { return it }
        val resolved = try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (e: Exception) {
            pkg.substringAfterLast('.')
        }
        appLabelCache[pkg] = resolved
        return resolved
    }

    private fun silentlyPauseMediaAudio() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .build()
            am.requestAudioFocus(focusRequest)
            mainHandler.postDelayed({
                try {
                    am.abandonAudioFocusRequest(focusRequest)
                } catch (e: Exception) {
                    // Ignored
                }
            }, 300L)
        } catch (e: Exception) {
            // Ignored
        }
    }

    private fun vibrateTick() {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? android.os.VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            vibrator?.vibrate(VibrationEffect.createOneShot(20, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (e: Exception) {
            // Ignored
        }
    }

    companion object {
        private const val CHANNEL_ID = "app_limits_guard_v2"
        private const val NOTIFICATION_ID = 1042
        private const val POLL_ACTIVE_IMMINENT_MS = 750L
        private const val POLL_ACTIVE_LIMITED_MS = 2000L
        private const val POLL_LOCKOUT_OVERLAY_MS = 2500L
        private const val POLL_IDLE_OTHER_MS = 3500L
        private const val POLL_HOME_FOREGROUND_MS = 5000L
        private const val EXACT_USAGE_RESYNC_MS = 30_000L

        private const val ACTION_SYNC = "com.shoki.launcher.action.SYNC_LIMITS"
        private const val ACTION_LAUNCHER_RESUMED = "com.shoki.launcher.action.LAUNCHER_RESUMED"
        private const val ACTION_APP_LAUNCHED = "com.shoki.launcher.action.APP_LAUNCHED"
        private const val EXTRA_PACKAGE_NAME = "extra_pkg"

        private var instance: WeakReference<AppLimitMonitorService>? = null

        fun syncMonitoringState(context: Context) {
            val appCtx = context.applicationContext
            val prefs = Prefs.getInstance(appCtx)
            val running = instance?.get()
            if (!prefs.hasConfiguredLimits()) {
                if (running != null) {
                    try {
                        appCtx.stopService(Intent(appCtx, AppLimitMonitorService::class.java))
                    } catch (e: Exception) {
                        // Ignored
                    }
                }
                return
            }

            if (!UsageHelper.hasUsagePermission(appCtx)) {
                if (running != null) {
                    try {
                        appCtx.stopService(Intent(appCtx, AppLimitMonitorService::class.java))
                    } catch (e: Exception) {
                        // Ignored
                    }
                }
                return
            }

            if (running != null && !running.isServiceDestroyed && running::monitorHandler.isInitialized) {
                running.monitorHandler.post {
                    running.cachedUsagePkg = null
                    if (running.isScreenInteractive && !running.isServiceDestroyed) {
                        running.scheduleNextPoll(200L)
                    }
                }
                return
            }

            val serviceIntent = Intent(appCtx, AppLimitMonitorService::class.java).apply {
                action = ACTION_SYNC
            }
            try {
                ContextCompat.startForegroundService(appCtx, serviceIntent)
            } catch (e: Exception) {
                // ForegroundServiceStartNotAllowedException on background OEM edge case
            }
        }

        fun onLauncherResumed(context: Context) {
            val running = instance?.get() ?: return
            if (running.isServiceDestroyed || !running::monitorHandler.isInitialized) return
            running.monitorHandler.post {
                running.onPackageEnteredForeground(context.packageName)
            }
        }

        fun onAppLaunchedFromLauncher(context: Context, packageName: String) {
            val running = instance?.get()
            if (running != null && !running.isServiceDestroyed && running::monitorHandler.isInitialized) {
                running.monitorHandler.post {
                    running.onPackageEnteredForeground(packageName)
                    if (running.isScreenInteractive && !running.isServiceDestroyed) {
                        running.evaluateCurrentForeground()
                        running.scheduleNextPoll(running.computePollDelayMs())
                    }
                }
            } else {
                val prefs = Prefs.getInstance(context.applicationContext)
                if (prefs.hasConfiguredLimits() && UsageHelper.hasUsagePermission(context)) {
                    try {
                        val intent = Intent(context.applicationContext, AppLimitMonitorService::class.java).apply {
                            action = ACTION_APP_LAUNCHED
                            putExtra(EXTRA_PACKAGE_NAME, packageName)
                        }
                        ContextCompat.startForegroundService(context.applicationContext, intent)
                    } catch (e: Exception) {
                        // Ignored
                    }
                }
            }
        }

        fun onAccessibilityPackageEntered(packageName: String) {
            val running = instance?.get() ?: return
            if (running.isServiceDestroyed || !running::monitorHandler.isInitialized) return
            running.monitorHandler.post {
                if (!running.isTransientOverlayPackage(packageName)) {
                    running.onPackageEnteredForeground(packageName)
                    running.evaluateCurrentForeground()
                }
            }
        }
    }
}
