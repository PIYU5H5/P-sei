package com.shoki.launcher.ui

import android.app.Activity
import android.app.Dialog
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import com.shoki.launcher.data.Prefs

/**
 * Checks for Google Play Store updates via AppUpdateManager (Binder IPC; no INTERNET permission).
 * Uses non-intrusive Flexible updates with a 24-hour prompt cooldown if dismissed.
 */
class InAppUpdateHelper(
    private val activity: AppCompatActivity,
    private val prefs: Prefs,
    private val canShowDialog: () -> Boolean,
    private val onDialogChanged: (Dialog?) -> Unit
) {

    companion object {
        private const val PROMPT_COOLDOWN_MS = 24 * 60 * 60 * 1000L
    }

    private val appUpdateManager: AppUpdateManager = AppUpdateManagerFactory.create(activity.applicationContext)
    private var hasCheckedThisSession = false
    private var hasShownRestartPrompt = false

    private val updateLauncher: ActivityResultLauncher<IntentSenderRequest> =
        activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) {
                prefs.lastUpdatePromptTimeMs = System.currentTimeMillis()
            }
        }

    private val installStateListener = InstallStateUpdatedListener { state ->
        if (state.installStatus() == InstallStatus.DOWNLOADED) {
            promptRestartToCompleteUpdate()
        }
    }

    init {
        appUpdateManager.registerListener(installStateListener)
    }

    fun checkForUpdates() {
        if (activity.isFinishing || activity.isDestroyed) return

        appUpdateManager.appUpdateInfo.addOnSuccessListener { info ->
            if (activity.isFinishing || activity.isDestroyed) return@addOnSuccessListener

            if (info.installStatus() == InstallStatus.DOWNLOADED) {
                promptRestartToCompleteUpdate()
                return@addOnSuccessListener
            }

            if (hasCheckedThisSession) return@addOnSuccessListener
            hasCheckedThisSession = true

            val now = System.currentTimeMillis()
            if (now - prefs.lastUpdatePromptTimeMs < PROMPT_COOLDOWN_MS) {
                return@addOnSuccessListener
            }

            if (info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE &&
                info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) &&
                info.availableVersionCode() > prefs.skippedUpdateVersionCode &&
                canShowDialog()
            ) {
                showUpdateAvailableDialog(info)
            }
        }
    }

    private fun showUpdateAvailableDialog(info: com.google.android.play.core.appupdate.AppUpdateInfo) {
        if (activity.isFinishing || activity.isDestroyed || !canShowDialog()) return

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Update Available")
            .setMessage("A new version of Shoki is available on Google Play.")
            .setPositiveButton("Download now") { _, _ ->
                try {
                    prefs.lastUpdatePromptTimeMs = System.currentTimeMillis()
                    val options = AppUpdateOptions.newBuilder(AppUpdateType.FLEXIBLE).build()
                    appUpdateManager.startUpdateFlowForResult(info, updateLauncher, options)
                } catch (e: Exception) {
                    // Defensive: Play Store unavailable or restricted
                }
            }
            .setNeutralButton("Remind me later") { _, _ ->
                prefs.lastUpdatePromptTimeMs = System.currentTimeMillis()
            }
            .setNegativeButton("Don't show") { _, _ ->
                prefs.skippedUpdateVersionCode = info.availableVersionCode()
            }
            .create()

        dialog.setOnCancelListener {
            prefs.lastUpdatePromptTimeMs = System.currentTimeMillis()
        }
        dialog.setOnDismissListener { onDialogChanged(null) }
        onDialogChanged(dialog)
        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
    }

    private fun promptRestartToCompleteUpdate() {
        if (hasShownRestartPrompt || activity.isFinishing || activity.isDestroyed || !canShowDialog()) {
            return
        }
        hasShownRestartPrompt = true

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Update Ready")
            .setMessage("A new version of Shoki has been downloaded. Restart now to apply the update.")
            .setPositiveButton("Restart") { _, _ ->
                try {
                    appUpdateManager.completeUpdate()
                } catch (e: Exception) {
                    // Ignored
                }
            }
            .setNegativeButton("Later", null)
            .create()

        dialog.setOnDismissListener { onDialogChanged(null) }
        onDialogChanged(dialog)
        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
    }

    fun showDemoUpdateDialog() {
        if (activity.isFinishing || activity.isDestroyed) return

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Update Available")
            .setMessage("A new version of Shoki is available on Google Play.")
            .setPositiveButton("Download now") { _, _ ->
                android.widget.Toast.makeText(
                    activity,
                    "Play Store flexible update starts here",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            .setNeutralButton("Remind me later") { _, _ ->
                prefs.lastUpdatePromptTimeMs = System.currentTimeMillis()
            }
            .setNegativeButton("Don't show") { _, _ ->
                android.widget.Toast.makeText(
                    activity,
                    "Update prompt silenced for this version",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            .create()

        dialog.setOnDismissListener { onDialogChanged(null) }
        onDialogChanged(dialog)
        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)
    }

    fun onDestroy() {
        try {
            appUpdateManager.unregisterListener(installStateListener)
        } catch (e: Exception) {
            // Ignored
        }
    }
}
