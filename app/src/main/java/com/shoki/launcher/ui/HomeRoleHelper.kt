package com.shoki.launcher.ui

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher

/**
 * Shared helper for querying and requesting Android's Default Home App (ROLE_HOME)
 * across API 26-34+ OEMs, avoiding duplicated role/settings resolution logic.
 */
object HomeRoleHelper {

    fun isDefaultHome(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_HOME)) {
                return roleManager.isRoleHeld(RoleManager.ROLE_HOME)
            }
        }
        return try {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.resolveActivity(
                    homeIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            resolved?.activityInfo?.packageName == context.packageName
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Launches the system ROLE_HOME prompt via [ActivityResultLauncher] (required on Android 10+
     * so PermissionController does not silently ignore the request), or falls back to
     * [Settings.ACTION_HOME_SETTINGS]. Returns true if RoleManager prompt was launched.
     */
    fun requestDefaultHome(context: Context, roleLauncher: ActivityResultLauncher<Intent>): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_HOME)) {
                if (roleManager.isRoleHeld(RoleManager.ROLE_HOME)) {
                    return false
                }
                try {
                    roleLauncher.launch(roleManager.createRequestRoleIntent(RoleManager.ROLE_HOME))
                    return true
                } catch (e: Exception) {
                    // Fall back to system Home settings below
                }
            }
        }
        openSystemHomeSettings(context)
        return false
    }

    fun openSystemHomeSettings(context: Context) {
        try {
            context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        } catch (e: Exception) {
            try {
                context.startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (e2: Exception) {
                Toast.makeText(context, "Unable to open Home Settings", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun launchHomeTask(context: Context) {
        try {
            val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            context.startActivity(homeIntent)
        } catch (e: Exception) {
            // Ignored
        }
    }
}
