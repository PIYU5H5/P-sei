package com.shoki.launcher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.shoki.launcher.ui.HomeRoleHelper

/**
 * Normal application entry point registered with android.intent.category.LAUNCHER.
 * Routes through the true CATEGORY_HOME task once Shoki holds Default Home, preventing
 * a duplicate non-Home launcher card from sitting in Recents.
 */
class LauncherActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            if (HomeRoleHelper.isDefaultHome(this)) {
                HomeRoleHelper.launchHomeTask(this)
            } else {
                val directIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
                startActivity(directIntent)
            }
        } catch (e: Exception) {
            // Defensive
        }
        finish()
        overridePendingTransition(0, 0)
    }
}
