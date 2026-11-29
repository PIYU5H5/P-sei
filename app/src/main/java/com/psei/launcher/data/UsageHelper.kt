package com.psei.launcher.data

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import java.util.Calendar

/**
 * Lightweight helper to query daily app screen-time usage from native UsageStatsManager.
 * - Uses strict local-midnight-aligned live UsageEvents timelines across all foreground user apps
 *   and active launcher sessions while excluding SystemUI, lockscreens, AOD, and system prompts,
 *   matching Android Device Settings / Digital Wellbeing.
 * - Uses the same exact UsageEvents state machine for second-accurate app time-limit enforcement.
 * Zero external libraries, zero battery drain, zero network calls.
 */
object UsageHelper {

    private const val EVENT_KEYGUARD_HIDDEN = 17
    private const val EVENT_KEYGUARD_SHOWN = 18
    private const val EVENT_DEVICE_SHUTDOWN = 26
    private const val EVENT_DEVICE_STARTUP = 27
    private const val PRE_MIDNIGHT_LOOKBACK_MS = 6 * 3600 * 1000L
    private const val MAX_SINGLE_SESSION_MS = 12 * 3600 * 1000L

    private val SYSTEM_CHROME_PACKAGES = setOf(
        "com.android.systemui",
        "android",
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
        "com.google.android.packageinstaller",
        "com.android.packageinstaller",
        "com.vivo.upslide",
        "com.vivo.floatingball",
        "com.samsung.android.app.aodservice",
        "com.vivo.alwayson",
        "com.miui.aod",
        "com.oplus.aod",
        "com.oneplus.aod"
    )

    private val SYSTEM_IGNORED_PACKAGES = SYSTEM_CHROME_PACKAGES + setOf(
        "com.bbk.launcher2",
        "com.android.launcher3",
        "com.vivo.simplelauncher",
        "com.vivo.privacylauncher",
        "com.google.android.apps.nexuslauncher",
        "com.sec.android.app.launcher",
        "com.miui.home",
        "com.mi.android.globallauncher",
        "com.oppo.launcher",
        "com.oneplus.launcher",
        "com.huawei.android.launcher",
        "com.hihonor.android.launcher",
        "com.transsion.hilauncher",
        "com.transsion.XOSLauncher",
        "com.motorola.launcher3"
    )

    @Volatile
    private var cachedLauncherPackages: Set<String>? = null
    @Volatile
    private var lastLauncherQueryTime: Long = 0L

    fun getIgnoredPackages(context: Context): Set<String> {
        val now = System.currentTimeMillis()
        val cached = cachedLauncherPackages
        if (cached != null && (now - lastLauncherQueryTime < 60_000L)) {
            return cached
        }

        val allIgnored = SYSTEM_IGNORED_PACKAGES.toMutableSet()
        allIgnored.add(context.packageName)

        try {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val activities = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            }
            for (resolveInfo in activities) {
                val pkg = resolveInfo.activityInfo?.packageName
                if (pkg != null) {
                    allIgnored.add(pkg)
                }
            }
        } catch (e: Exception) {
            // Fallback to static set
        }

        cachedLauncherPackages = allIgnored
        lastLauncherQueryTime = now
        return allIgnored
    }

    fun getStartOfDayMillis(): Long {
        val calendar = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return calendar.timeInMillis
    }

    /**
     * Checks if the user has granted PACKAGE_USAGE_STATS permission to P-Sei.
     */
    fun hasUsagePermission(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /**
     * Checks if "Display over other apps" (SYSTEM_ALERT_WINDOW) is granted.
     */
    fun hasOverlayPermission(context: Context): Boolean {
        return Settings.canDrawOverlays(context)
    }

    /**
     * Opens system Usage Access settings page.
     */
    fun openUsageAccessSettings(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            try {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (e2: Exception) {
                // Ignored
            }
        }
    }

    /**
     * Opens system "Display over other apps" permission screen directly for P-Sei.
     */
    fun openOverlayPermissionSettings(context: Context) {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            try {
                context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (e2: Exception) {
                openUsageAccessSettings(context)
            }
        }
    }

    /**
     * Core single-timeline UsageEvents engine anchored to local midnight (00:00:00).
     * Queries a short pre-midnight lookback so sessions crossing midnight are trimmed cleanly
     * at [startOfDay], ensures overlapping activities never double-count wall-clock time,
     * and pauses counting whenever the screen becomes non-interactive or locked.
     */
    /**
     * Collects per-package foreground durations since local midnight [startOfDay] from live UsageEvents.
     * Uses a short pre-midnight lookback so sessions crossing midnight are clamped cleanly at [startOfDay],
     * prevents overlapping multi-activity double counting, and closes sessions on screen-off / keyguard.
     */
    private fun queryTodayEventsPerPackage(
        context: Context,
        usageStatsManager: UsageStatsManager,
        startOfDay: Long,
        now: Long,
        targetPackage: String?,
        nonCountedPackages: Set<String>
    ): Map<String, Long> {
        val perPackage = HashMap<String, Long>()
        val queryStart = (startOfDay - PRE_MIDNIGHT_LOOKBACK_MS).coerceAtLeast(0L)

        val events = try {
            usageStatsManager.queryEvents(queryStart, now)
        } catch (e: Exception) {
            return perPackage
        } ?: return perPackage

        var activePackage: String? = null
        var sessionStart = -1L
        var isScreenInteractive = true
        val activeCounts = HashMap<String, Int>()
        val event = UsageEvents.Event()

        fun commitSession(endTs: Long) {
            val pkg = activePackage ?: return
            if (sessionStart == -1L || !isScreenInteractive) return
            val clampedStart = maxOf(sessionStart, startOfDay)
            val clampedEnd = minOf(endTs, now)
            val delta = clampedEnd - clampedStart
            if (delta in 1 until MAX_SINGLE_SESSION_MS) {
                if (targetPackage == null || pkg == targetPackage) {
                    perPackage[pkg] = (perPackage[pkg] ?: 0L) + delta
                }
            }
        }

        fun closeActiveSession(endTs: Long) {
            commitSession(endTs)
            activePackage = null
            sessionStart = -1L
            activeCounts.clear()
        }

        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val ts = event.timeStamp
            if (ts < queryStart || ts > now) continue

            when (event.eventType) {
                UsageEvents.Event.SCREEN_INTERACTIVE,
                EVENT_KEYGUARD_HIDDEN -> {
                    isScreenInteractive = true
                }
                UsageEvents.Event.SCREEN_NON_INTERACTIVE,
                EVENT_DEVICE_SHUTDOWN -> {
                    closeActiveSession(ts)
                    isScreenInteractive = false
                }
                EVENT_DEVICE_STARTUP -> {
                    activePackage = null
                    sessionStart = -1L
                    activeCounts.clear()
                    isScreenInteractive = true
                }
                EVENT_KEYGUARD_SHOWN -> {
                    closeActiveSession(ts)
                }
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    val pkg = event.packageName ?: continue
                    val compKey = event.className.orEmpty()
                    if (nonCountedPackages.contains(pkg)) {
                        closeActiveSession(ts)
                    } else {
                        if (activePackage != null && activePackage != pkg) {
                            closeActiveSession(ts)
                        }
                        if (activePackage == null) {
                            activePackage = pkg
                            sessionStart = ts
                        }
                        activeCounts[compKey] = (activeCounts[compKey] ?: 0) + 1
                    }
                }
                UsageEvents.Event.ACTIVITY_PAUSED -> {
                    val pkg = event.packageName ?: continue
                    if (activePackage == pkg) {
                        val compKey = event.className.orEmpty()
                        val prev = activeCounts[compKey] ?: 0
                        if (prev <= 1) {
                            activeCounts.remove(compKey)
                        } else {
                            activeCounts[compKey] = prev - 1
                        }
                        if (activeCounts.isEmpty()) {
                            closeActiveSession(ts)
                        }
                    }
                }
            }
        }

        if (activePackage != null && sessionStart != -1L && isScreenInteractive) {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (powerManager?.isInteractive != false) {
                commitSession(now)
            }
        }

        return perPackage
    }

    /**
     * Collects per-package foreground durations from INTERVAL_DAILY buckets that strictly started
     * today ([firstTimeStamp] >= [startOfDay]), recovering usage when raw UsageEvents were trimmed
     * or cleared (e.g. reinstall or ring-buffer rollover) without ever pulling yesterday's data.
     */
    private fun queryTodayOnlyBucketsPerPackage(
        usageStatsManager: UsageStatsManager,
        startOfDay: Long,
        now: Long,
        targetPackage: String?,
        nonCountedPackages: Set<String>
    ): Map<String, Long> {
        val perPackage = HashMap<String, Long>()
        val stats = try {
            usageStatsManager.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startOfDay, now)
        } catch (e: Exception) {
            null
        } ?: return perPackage

        val maxTodayWindow = (now - startOfDay).coerceAtLeast(0L)
        for (stat in stats) {
            val pkg = stat.packageName ?: continue
            if (nonCountedPackages.contains(pkg)) continue
            if (targetPackage != null && pkg != targetPackage) continue
            if (stat.firstTimeStamp >= startOfDay && stat.lastTimeUsed >= startOfDay && stat.totalTimeInForeground > 0L) {
                val updated = ((perPackage[pkg] ?: 0L) + stat.totalTimeInForeground).coerceAtMost(maxTodayWindow)
                perPackage[pkg] = updated
            }
        }
        return perPackage
    }

    /**
     * Returns real-time active foreground usage in milliseconds today (since local midnight)
     * for a specific package, including any ongoing active foreground session right now.
     */
    fun getTodayUsageMillis(context: Context, packageName: String): Long {
        if (!hasUsagePermission(context)) return 0L
        val usageStatsManager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return 0L
        val startOfDay = getStartOfDayMillis()
        val now = System.currentTimeMillis()
        if (now <= startOfDay) return 0L

        val eventsMap = queryTodayEventsPerPackage(
            context = context,
            usageStatsManager = usageStatsManager,
            startOfDay = startOfDay,
            now = now,
            targetPackage = packageName,
            nonCountedPackages = SYSTEM_CHROME_PACKAGES
        )
        val bucketsMap = queryTodayOnlyBucketsPerPackage(
            usageStatsManager = usageStatsManager,
            startOfDay = startOfDay,
            now = now,
            targetPackage = packageName,
            nonCountedPackages = SYSTEM_CHROME_PACKAGES
        )
        return maxOf(eventsMap[packageName] ?: 0L, bucketsMap[packageName] ?: 0L)
    }

    /**
     * Returns total active foreground time spent on a specific app today (strictly since local midnight) in minutes.
     */
    fun getTodayUsageMinutes(context: Context, packageName: String): Int {
        return (getTodayUsageMillis(context, packageName) / 60_000L).toInt()
    }

    /**
     * Returns the total active screen time today (strictly since local midnight 00:00:00)
     * in minutes, matching Android Device Settings / Digital Wellbeing.
     * Combines live local-midnight UsageEvents with today-only INTERVAL_DAILY buckets
     * (firstTimeStamp >= startOfDay) per package so neither UTC rollover nor event-buffer
     * pruning/reinstall gaps cause discrepancies.
     */
    fun getTotalScreenTimeTodayMinutes(context: Context): Int {
        if (!hasUsagePermission(context)) return -1
        val usageStatsManager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return -1
        val startOfDay = getStartOfDayMillis()
        val now = System.currentTimeMillis()
        if (now <= startOfDay) return 0

        val eventsMap = queryTodayEventsPerPackage(
            context = context,
            usageStatsManager = usageStatsManager,
            startOfDay = startOfDay,
            now = now,
            targetPackage = null,
            nonCountedPackages = SYSTEM_CHROME_PACKAGES
        )
        val bucketsMap = queryTodayOnlyBucketsPerPackage(
            usageStatsManager = usageStatsManager,
            startOfDay = startOfDay,
            now = now,
            targetPackage = null,
            nonCountedPackages = SYSTEM_CHROME_PACKAGES
        )

        var totalMillis = 0L
        val allPackages = HashSet<String>(eventsMap.size + bucketsMap.size)
        allPackages.addAll(eventsMap.keys)
        allPackages.addAll(bucketsMap.keys)
        for (pkg in allPackages) {
            totalMillis += maxOf(eventsMap[pkg] ?: 0L, bucketsMap[pkg] ?: 0L)
        }
        return (totalMillis / 60_000L).toInt()
    }

    /**
     * Formats screen time minutes into a clean, minimal string (e.g. "45m screen time today" or "1h 58m screen time today").
     */
    fun formatScreenTime(minutes: Int): String {
        if (minutes < 0) return "Tap to show screen time"
        if (minutes == 0) return "0m screen time today"
        if (minutes < 60) {
            return "${minutes}m screen time today"
        }
        val hours = minutes / 60
        val mins = minutes % 60
        return if (mins > 0) {
            "${hours}h ${mins}m screen time today"
        } else {
            "${hours}h screen time today"
        }
    }
}
