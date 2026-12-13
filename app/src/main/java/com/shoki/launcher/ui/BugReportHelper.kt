package com.shoki.launcher.ui

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.pm.PackageInfoCompat
import com.shoki.launcher.R
import com.shoki.launcher.data.Prefs
import com.shoki.launcher.databinding.DialogBugReportBinding

/**
 * In-app bug report form builder and mailto: dispatcher.
 * Keeps Shoki 100% offline (zero INTERNET permission, zero embedded SMTP credentials)
 * while pre-filling the user's email app with structured diagnostics.
 */
object BugReportHelper {

    private val BUG_AREAS = arrayOf(
        "Frame Drops / Lag",
        "Recents / Gestures",
        "Crash / Freeze",
        "UI / Layout Overlap",
        "App Limits / Widgets",
        "Other"
    )

    fun getAppVersionName(context: Context): String {
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            info.versionName ?: "1.0.0"
        } catch (e: Exception) {
            "1.0.0"
        }
    }

    private fun getAppVersionDetail(context: Context): String {
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            val code = PackageInfoCompat.getLongVersionCode(info)
            "${info.versionName ?: "1.0.0"} ($code)"
        } catch (e: Exception) {
            "1.0.0"
        }
    }

    fun showBugReportDialog(
        context: Context,
        hideStatusBar: Boolean,
        onDismissed: () -> Unit = {}
    ): Dialog {
        val dialog = Dialog(context)
        val dialogBinding = DialogBugReportBinding.inflate(LayoutInflater.from(context))
        dialog.setContentView(dialogBinding.root)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout(
            ScreenUtils.getDialogWidth(context, 520),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

        var selectedAreaIndex = 0
        dialogBinding.tvBugAreaValue.text = "${BUG_AREAS[selectedAreaIndex]} ▾"

        dialogBinding.rowBugArea.setOnClickListener {
            val picker = AlertDialog.Builder(context)
                .setTitle(R.string.bug_report_area_label)
                .setSingleChoiceItems(BUG_AREAS, selectedAreaIndex) { choiceDialog, which ->
                    selectedAreaIndex = which
                    dialogBinding.tvBugAreaValue.text = "${BUG_AREAS[which]} ▾"
                    choiceDialog.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .create()
            InsetsUtils.showDialogPreservingStatusBar(picker, hideStatusBar)
        }

        dialogBinding.rowAttachDeviceInfo.setOnClickListener {
            dialogBinding.switchAttachDeviceInfo.toggle()
        }

        dialogBinding.btnCancelBugReport.setOnClickListener {
            dialog.dismiss()
        }

        dialogBinding.btnSendBugReport.setOnClickListener {
            val description = dialogBinding.etBugDescription.text.toString().trim()
            if (description.isEmpty()) {
                Toast.makeText(context, R.string.bug_report_empty_error, Toast.LENGTH_SHORT).show()
                dialogBinding.etBugDescription.requestFocus()
                return@setOnClickListener
            }

            val steps = dialogBinding.etBugSteps.text.toString().trim()
            val includeDiagnostics = dialogBinding.switchAttachDeviceInfo.isChecked
            val area = BUG_AREAS[selectedAreaIndex]

            if (launchBugReportEmail(context, area, description, steps, includeDiagnostics)) {
                dialog.dismiss()
            }
        }

        dialog.setOnDismissListener {
            onDismissed()
        }

        InsetsUtils.showDialogPreservingStatusBar(dialog, hideStatusBar)
        return dialog
    }

    private fun launchBugReportEmail(
        context: Context,
        area: String,
        description: String,
        steps: String,
        includeDiagnostics: Boolean
    ): Boolean {
        val versionName = getAppVersionName(context)
        val subject = "[Shoki Bug] $area - v$versionName (${Build.MODEL})"

        val bodyBuilder = StringBuilder().apply {
            appendLine("Bug Area: $area")
            appendLine()
            appendLine("What happened:")
            appendLine(description)
            if (steps.isNotEmpty()) {
                appendLine()
                appendLine("Expected vs actual behavior:")
                appendLine(steps)
            }
            if (includeDiagnostics) {
                val prefs = Prefs.getInstance(context)
                appendLine()
                appendLine("---")
                appendLine("Diagnostics:")
                appendLine("App: Shoki ${getAppVersionDetail(context)}")
                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
                appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                appendLine("Default Home: ${if (HomeRoleHelper.isDefaultHome(context)) "Yes" else "No"}")
                appendLine("Theme: ${prefs.theme}")
            }
        }
        val body = bodyBuilder.toString().trimEnd()
        val recipient = context.getString(R.string.bug_report_email).trim()

        if (recipient.isEmpty()) {
            copyToClipboard(context, "$subject\n\n$body")
            Toast.makeText(
                context,
                "Support email not set yet — report copied to clipboard",
                Toast.LENGTH_LONG
            ).show()
            return false
        }

        val mailtoUri = Uri.parse(
            "mailto:" + Uri.encode(recipient) +
                "?subject=" + Uri.encode(subject) +
                "&body=" + Uri.encode(body)
        )
        val mailIntent = Intent(Intent.ACTION_SENDTO, mailtoUri).apply {
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
        }

        return try {
            context.startActivity(Intent.createChooser(mailIntent, "Send bug report via"))
            true
        } catch (e: ActivityNotFoundException) {
            copyToClipboard(context, "To: $recipient\nSubject: $subject\n\n$body")
            Toast.makeText(
                context,
                "No email app found — report copied to clipboard for $recipient",
                Toast.LENGTH_LONG
            ).show()
            false
        }
    }

    private fun copyToClipboard(context: Context, text: String) {
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Shoki Bug Report", text))
        } catch (e: Exception) {
            // Ignored
        }
    }
}
