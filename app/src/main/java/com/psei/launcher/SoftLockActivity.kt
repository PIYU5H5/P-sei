package com.psei.launcher

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.psei.launcher.data.Prefs

/**
 * Minimal pure-black timeout screen lock activity.
 *
 * Why this solves both Google Pay AND Biometric/Fingerprint unlock universally across all OEMs:
 * - Never uses AccessibilityService -> Google Pay, PhonePe, Paytm, and banking apps run 100% unblocked.
 * - Never calls DevicePolicyManager.lockNow() -> Android allows Fingerprint / Biometrics on next unlock.
 * - Immediately darkens screen visually to black while temporarily reducing system screen-off timeout,
 *   then restores the exact user timeout as soon as the screen turns off (or on tap/cancel).
 */
class SoftLockActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                finishAndRestore()
            }
        }
    }

    private val safetyTimeoutRunnable = Runnable {
        // Fallback safety in case OEM / USB "Stay Awake" prevented screen-off
        finishAndRestore()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        window.attributes = window.attributes.apply {
            screenBrightness = 0.005f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())

        val blackView = View(this).apply {
            setBackgroundColor(Color.BLACK)
            setOnClickListener {
                finishAndRestore()
            }
        }
        setContentView(blackView)

        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenOffReceiver, filter)
        }

        // Max 45s safety guard if phone has "Stay awake while charging" active
        handler.postDelayed(safetyTimeoutRunnable, 45_000L)
    }

    override fun onStop() {
        super.onStop()
        finishAndRestore()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        finishAndRestore()
    }

    override fun onDestroy() {
        handler.removeCallbacks(safetyTimeoutRunnable)
        try {
            unregisterReceiver(screenOffReceiver)
        } catch (e: Exception) {
            // Ignored
        }
        restoreTimeoutIfNeeded(this)
        super.onDestroy()
    }

    private fun finishAndRestore() {
        handler.removeCallbacks(safetyTimeoutRunnable)
        restoreTimeoutIfNeeded(this)
        if (!isFinishing) {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {

        fun canWriteSettings(context: Context): Boolean {
            return Settings.System.canWrite(context)
        }

        fun promptWriteSettingsPermission(context: Context) {
            AlertDialog.Builder(context)
                .setTitle("Modify System Settings")
                .setMessage(
                    "To turn off your screen on double-tap while keeping Fingerprint unlock and Google Pay / UPI working, " +
                        "allow P-Sei to modify screen timeout temporarily."
                )
                .setPositiveButton("Allow in Settings") { _, _ ->
                    openWriteSettingsPermission(context)
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        fun openWriteSettingsPermission(context: Context) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:${context.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (e: Exception) {
                try {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                } catch (e2: Exception) {
                    // Ignored
                }
            }
        }

        fun lockScreen(activity: Activity): Boolean {
            if (!canWriteSettings(activity)) return false

            val prefs = Prefs.getInstance(activity)
            if (prefs.savedSoftLockTimeoutMs <= 0) {
                val currentTimeout = try {
                    Settings.System.getInt(
                        activity.contentResolver,
                        Settings.System.SCREEN_OFF_TIMEOUT,
                        60_000
                    )
                } catch (e: Exception) {
                    60_000
                }
                prefs.savedSoftLockTimeoutMs = currentTimeout.coerceAtLeast(15_000)
            }

            return try {
                Settings.System.putInt(
                    activity.contentResolver,
                    Settings.System.SCREEN_OFF_TIMEOUT,
                    1000
                )
                val lockIntent = Intent(activity, SoftLockActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
                }
                activity.startActivity(lockIntent)
                @Suppress("DEPRECATION")
                activity.overridePendingTransition(0, 0)
                true
            } catch (e: Exception) {
                restoreTimeoutIfNeeded(activity)
                false
            }
        }

        fun restoreTimeoutIfNeeded(context: Context) {
            val prefs = Prefs.getInstance(context)
            val saved = prefs.savedSoftLockTimeoutMs
            if (saved > 0) {
                prefs.savedSoftLockTimeoutMs = -1
                if (canWriteSettings(context)) {
                    try {
                        Settings.System.putInt(
                            context.contentResolver,
                            Settings.System.SCREEN_OFF_TIMEOUT,
                            saved
                        )
                    } catch (e: Exception) {
                        // Ignored
                    }
                }
            }
        }
    }
}
