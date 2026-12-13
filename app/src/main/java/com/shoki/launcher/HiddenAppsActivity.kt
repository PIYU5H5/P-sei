package com.shoki.launcher

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import com.shoki.launcher.data.AppModel
import com.shoki.launcher.data.AppRepository
import com.shoki.launcher.data.Prefs
import com.shoki.launcher.databinding.ActivityHiddenAppsBinding
import com.shoki.launcher.ui.HiddenAppsAdapter
import com.shoki.launcher.ui.InsetsUtils
import com.shoki.launcher.ui.ScreenUtils
import com.shoki.launcher.ui.ThemeUtils

/**
 * Activity for viewing and restoring hidden apps.
 */
class HiddenAppsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHiddenAppsBinding
    private lateinit var prefs: Prefs
    private lateinit var appRepo: AppRepository
    private lateinit var adapter: HiddenAppsAdapter

    private fun applyCustomTheme() {
        setTheme(ThemeUtils.resolveThemeResId(this, prefs))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ScreenUtils.applyOrientationPolicy(this)
        prefs = Prefs.getInstance(this)
        applyCustomTheme()
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        appRepo = AppRepository.getInstance(this)

        binding = ActivityHiddenAppsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ScreenUtils.applyResponsiveMaxWidth(binding.hiddenHeader, 720)
        ScreenUtils.applyResponsiveMaxWidth(binding.rvHiddenApps, 720)

        setupInsets()
        InsetsUtils.applyStatusBarBehavior(window, prefs.hideStatusBar)
        InsetsUtils.attachStatusBarGuard(window) { prefs.hideStatusBar }
        setupRecyclerView()

        binding.btnBackHidden.setOnClickListener {
            finish()
        }

        loadHiddenApps()
    }

    override fun onResume() {
        super.onResume()
        InsetsUtils.applyStatusBarBehavior(window, prefs.hideStatusBar)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            InsetsUtils.applyStatusBarBehavior(window, prefs.hideStatusBar)
        }
    }

    private fun setupInsets() {
        InsetsUtils.applySystemWindowInsets(
            topView = binding.hiddenHeader,
            bottomView = binding.rvHiddenApps
        )
    }

    private fun setupRecyclerView() {
        adapter = HiddenAppsAdapter { appToUnhide ->
            prefs.setAppHidden(appToUnhide.componentKey, false)
            appRepo.reloadAppsAsync()
            loadHiddenApps()
        }

        binding.rvHiddenApps.apply {
            layoutManager = LinearLayoutManager(this@HiddenAppsActivity)
            adapter = this@HiddenAppsActivity.adapter
            setHasFixedSize(true)
        }
    }

    private fun loadHiddenApps() {
        val hiddenKeys = prefs.hiddenPackages
        val allApps = appRepo.getCachedApps()
        val hiddenList = allApps.filter { hiddenKeys.contains(it.componentKey) }

        adapter.submitList(hiddenList)
        binding.tvEmptyHidden.isVisible = hiddenList.isEmpty()
    }
}
