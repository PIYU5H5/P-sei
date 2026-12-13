package com.shoki.launcher

import android.app.Application
import com.shoki.launcher.billing.BillingManager
import com.shoki.launcher.data.Prefs
import com.shoki.launcher.service.AppLimitMonitorService
import com.shoki.launcher.ui.ThemeUtils

/**
 * Application entry point.
 * Initializes default night mode early before activity view inflation.
 * Starts BillingManager to auto-sync Google Play subscriptions.
 */
class ShokiApp : Application() {

    override fun onCreate() {
        super.onCreate()
        applyThemeSetting()
        BillingManager.getInstance(this).startConnection()
        AppLimitMonitorService.syncMonitoringState(this)
    }

    fun applyThemeSetting() {
        ThemeUtils.applyNightMode(Prefs.getInstance(this))
    }
}
