package com.shoki.launcher.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.SizeF
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.shoki.launcher.R
import com.shoki.launcher.data.AppRepository
import com.shoki.launcher.data.Prefs
import com.shoki.launcher.databinding.DialogAppPickerBinding

/**
 * Manages the dedicated Widgets section using Android's AppWidgetHost & AppWidgetManager.
 * Supports system and third-party app widgets, live visual previews in the picker,
 * binding, configuration, interactive drag-to-resize handles, reordering, and removal.
 */
class WidgetShelfController(
    private val activity: AppCompatActivity,
    private val prefs: Prefs,
    private val appRepo: AppRepository,
    private val widgetsListContainer: LinearLayout,
    private val tvEmptyWidgets: TextView,
    private val btnEditWidgets: TextView,
    private val bindLauncher: ActivityResultLauncher<Intent>,
    private val onDialogChanged: (Dialog?) -> Unit
) {

    companion object {
        const val APPWIDGET_HOST_ID = 1024
        const val REQUEST_CONFIGURE_WIDGET = 4012
        private const val MIN_WIDGET_WIDTH_DP = 110
        private const val MIN_WIDGET_HEIGHT_DP = 72
        private const val MAX_WIDGET_HEIGHT_DP = 560
    }

    private val appWidgetManager: AppWidgetManager = AppWidgetManager.getInstance(activity)
    private val appWidgetHost: AppWidgetHost = AppWidgetHost(activity, APPWIDGET_HOST_ID)

    private var pendingAppWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var pendingProvider: AppWidgetProviderInfo? = null
    private var isEditMode: Boolean = false
    private var isListening: Boolean = false

    fun onStart() {
        if (isListening) return
        try {
            appWidgetHost.startListening()
            isListening = true
        } catch (e: Exception) {
            // Defensive: some OEMs restrict background host listening
        }
    }

    fun onStop() {
        if (!isListening) return
        try {
            appWidgetHost.stopListening()
        } catch (e: Exception) {
            // Ignored
        } finally {
            isListening = false
        }
    }

    fun toggleEditMode() {
        isEditMode = !isEditMode
        btnEditWidgets.text = activity.getString(
            if (isEditMode) R.string.done_editing else R.string.edit_widgets
        )
        renderWidgets()
    }

    fun exitEditModeIfActive() {
        if (isEditMode) {
            isEditMode = false
            btnEditWidgets.text = activity.getString(R.string.edit_widgets)
            renderWidgets()
        }
    }

    fun handleBindResult(resultCode: Int) {
        val widgetId = pendingAppWidgetId
        val provider = pendingProvider
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID || provider == null) {
            clearPendingWidget()
            return
        }
        if (resultCode == Activity.RESULT_OK) {
            launchConfigureOrFinalize(widgetId, provider)
        } else {
            deleteWidgetIdSafely(widgetId)
            clearPendingWidget()
        }
    }

    fun handleConfigureResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQUEST_CONFIGURE_WIDGET) return false
        val widgetId = data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pendingAppWidgetId)
            ?: pendingAppWidgetId
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            clearPendingWidget()
            return true
        }
        if (resultCode == Activity.RESULT_OK) {
            val info = appWidgetManager.getAppWidgetInfo(widgetId) ?: pendingProvider
            finalizeWidgetAddition(widgetId, info)
        } else {
            deleteWidgetIdSafely(widgetId)
        }
        clearPendingWidget()
        return true
    }

    fun openWidgetPicker() {
        val dialog = Dialog(activity, android.R.style.Theme_NoTitleBar)
        val pickerBinding = DialogAppPickerBinding.inflate(activity.layoutInflater)
        dialog.setContentView(pickerBinding.root)
        ScreenUtils.applyPickerDialogWindowSize(dialog, activity)

        pickerBinding.tvPickerTitle.text = activity.getString(R.string.title_widgets)
        pickerBinding.btnClearOption.isVisible = false
        pickerBinding.etPickerSearch.hint = activity.getString(R.string.search_widgets_hint)

        val adapter = WidgetProviderAdapter(activity) { entry ->
            dialog.dismiss()
            startAddWidgetFlow(entry.info)
        }

        pickerBinding.rvPickerApps.apply {
            layoutManager = LinearLayoutManager(activity)
            this.adapter = adapter
            setHasFixedSize(false)
        }

        pickerBinding.etPickerSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                adapter.filter(s?.toString().orEmpty())
            }
        })

        dialog.setOnDismissListener { onDialogChanged(null) }
        onDialogChanged(dialog)
        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)

        appRepo.executeInBackground {
            val providers = loadSortedWidgetProviders()
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed && dialog.isShowing) {
                    adapter.submitList(providers)
                }
            }
        }
    }

    fun renderWidgets() {
        onStart()
        widgetsListContainer.removeAllViews()
        ScreenUtils.applyResponsiveMaxWidth(widgetsListContainer, 680)

        val stored = prefs.getHostedWidgets()
        val valid = ArrayList<Prefs.HostedWidgetItem>(stored.size)
        var changed = false

        for (item in stored) {
            val info = appWidgetManager.getAppWidgetInfo(item.appWidgetId)
            if (info != null) {
                valid.add(item)
            } else {
                deleteWidgetIdSafely(item.appWidgetId)
                changed = true
            }
        }
        if (changed) {
            prefs.saveHostedWidgets(valid)
        }

        val hasWidgets = valid.isNotEmpty()
        tvEmptyWidgets.isVisible = !hasWidgets
        btnEditWidgets.isVisible = hasWidgets
        if (!hasWidgets && isEditMode) {
            isEditMode = false
            btnEditWidgets.text = activity.getString(R.string.edit_widgets)
        }

        val density = activity.resources.displayMetrics.density
        val cardGapPx = (14 * density).toInt()
        val maxContainerWidthDp = computeMaxContainerWidthDp()

        valid.forEachIndexed { index, item ->
            val info = appWidgetManager.getAppWidgetInfo(item.appWidgetId) ?: return@forEachIndexed
            val card = buildWidgetItemView(
                item = item,
                info = info,
                index = index,
                totalCount = valid.size,
                maxWidthDp = maxContainerWidthDp,
                bottomMarginPx = if (index < valid.lastIndex) cardGapPx else 0
            )
            widgetsListContainer.addView(card)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildWidgetItemView(
        item: Prefs.HostedWidgetItem,
        info: AppWidgetProviderInfo,
        index: Int,
        totalCount: Int,
        maxWidthDp: Int,
        bottomMarginPx: Int
    ): View {
        val density = activity.resources.displayMetrics.density
        val resolvedWidthDp = if (item.widthDp in MIN_WIDGET_WIDTH_DP..maxWidthDp) {
            item.widthDp
        } else {
            maxWidthDp
        }
        val resolvedHeightDp = if (item.heightDp > 0) {
            item.heightDp.coerceIn(MIN_WIDGET_HEIGHT_DP, MAX_WIDGET_HEIGHT_DP)
        } else {
            computeDefaultHeightDp(info)
        }

        val outerWrapper = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = bottomMarginPx
            }
        }

        if (isEditMode) {
            val controls = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (6 * density).toInt()
                }
            }

            if (index > 0) {
                controls.addView(makeActionChip("↑") {
                    moveWidget(index, index - 1)
                })
            }
            if (index < totalCount - 1) {
                controls.addView(makeActionChip("↓") {
                    moveWidget(index, index + 1)
                })
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                (info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE) != 0 &&
                info.configure != null
            ) {
                controls.addView(makeActionChip("Configure") {
                    reconfigureWidget(item.appWidgetId)
                })
            }
            controls.addView(makeActionChip("Remove") {
                removeWidget(item.appWidgetId)
            })
            outerWrapper.addView(controls)
        }

        val widthPx = if (item.widthDp in MIN_WIDGET_WIDTH_DP..maxWidthDp) {
            (resolvedWidthDp * density).toInt()
        } else {
            ViewGroup.LayoutParams.MATCH_PARENT
        }
        val heightPx = (resolvedHeightDp * density).toInt()

        val frame = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(widthPx, heightPx)
            if (isEditMode) {
                val strokeColor = resolveThemeColor(R.attr.primaryTextColor)
                background = GradientDrawable().apply {
                    setColor(Color.TRANSPARENT)
                    setStroke((1.5f * density).toInt().coerceAtLeast(2), strokeColor)
                    cornerRadius = 14f * density
                }
                val pad = (4 * density).toInt()
                setPadding(pad, pad, pad, pad)
            }
        }

        val hostView: AppWidgetHostView? = try {
            appWidgetHost.createView(activity, item.appWidgetId, info).apply {
                setAppWidget(item.appWidgetId, info)
                updateWidgetHostSize(this, resolvedWidthDp, resolvedHeightDp)
            }
        } catch (e: Exception) {
            null
        }

        if (hostView != null) {
            // Long-press anywhere on the widget enters resize/edit mode without blocking normal taps
            val longPressDetector = GestureDetector(
                activity,
                object : GestureDetector.SimpleOnGestureListener() {
                    override fun onLongPress(e: MotionEvent) {
                        if (!isEditMode) {
                            toggleEditMode()
                        }
                    }
                }
            )
            val touchWrapper = object : FrameLayout(activity) {
                override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                    longPressDetector.onTouchEvent(ev)
                    return false
                }
            }
            touchWrapper.addView(
                hostView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            frame.addView(
                touchWrapper,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        } else {
            val errorTv = TextView(activity).apply {
                text = "Unable to load widget"
                gravity = Gravity.CENTER
                setTextColor(resolveThemeColor(R.attr.secondaryTextColor))
            }
            frame.addView(errorTv)
        }

        if (isEditMode && hostView != null) {
            attachResizeHandles(
                frame = frame,
                hostView = hostView,
                item = item,
                info = info,
                initialWidthDp = resolvedWidthDp,
                initialHeightDp = resolvedHeightDp,
                maxWidthDp = maxWidthDp
            )
        }

        outerWrapper.addView(frame)
        return outerWrapper
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachResizeHandles(
        frame: FrameLayout,
        hostView: AppWidgetHostView,
        item: Prefs.HostedWidgetItem,
        info: AppWidgetProviderInfo,
        initialWidthDp: Int,
        initialHeightDp: Int,
        maxWidthDp: Int
    ) {
        val density = activity.resources.displayMetrics.density
        val minW = ((info.minResizeWidth / density).toInt()).coerceIn(MIN_WIDGET_WIDTH_DP, maxWidthDp)
        val minH = ((info.minResizeHeight / density).toInt()).coerceIn(MIN_WIDGET_HEIGHT_DP, MAX_WIDGET_HEIGHT_DP)
        val canResizeH = (info.resizeMode and AppWidgetProviderInfo.RESIZE_HORIZONTAL) != 0 ||
            info.resizeMode == AppWidgetProviderInfo.RESIZE_BOTH
        val canResizeV = (info.resizeMode and AppWidgetProviderInfo.RESIZE_VERTICAL) != 0 ||
            info.resizeMode == AppWidgetProviderInfo.RESIZE_BOTH ||
            info.resizeMode == AppWidgetProviderInfo.RESIZE_NONE // allow vertical fallback so user can always adjust height

        val handleColor = resolveThemeColor(R.attr.primaryTextColor)

        var currentWidthDp = initialWidthDp
        var currentHeightDp = initialHeightDp

        fun makeHandleView(widthDp: Int, heightDp: Int, gravity: Int, horizontal: Boolean, vertical: Boolean): View {
            val pill = View(activity).apply {
                background = GradientDrawable().apply {
                    setColor(handleColor)
                    cornerRadius = 8f * density
                }
            }
            val hitTarget = FrameLayout(activity).apply {
                layoutParams = FrameLayout.LayoutParams(
                    (36 * density).toInt(),
                    (36 * density).toInt(),
                    gravity
                )
                addView(
                    pill,
                    FrameLayout.LayoutParams(
                        (widthDp * density).toInt(),
                        (heightDp * density).toInt(),
                        Gravity.CENTER
                    )
                )
            }

            var startRawX = 0f
            var startRawY = 0f
            var startW = currentWidthDp
            var startH = currentHeightDp

            hitTarget.setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        startRawX = event.rawX
                        startRawY = event.rawY
                        startW = currentWidthDp
                        startH = currentHeightDp
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dxDp = ((event.rawX - startRawX) / density).toInt()
                        val dyDp = ((event.rawY - startRawY) / density).toInt()
                        if (horizontal) {
                            currentWidthDp = (startW + dxDp).coerceIn(minW, maxWidthDp)
                        }
                        if (vertical) {
                            currentHeightDp = (startH + dyDp).coerceIn(minH, MAX_WIDGET_HEIGHT_DP)
                        }
                        val lp = frame.layoutParams
                        if (horizontal) {
                            lp.width = if (currentWidthDp >= maxWidthDp - 4) {
                                ViewGroup.LayoutParams.MATCH_PARENT
                            } else {
                                (currentWidthDp * density).toInt()
                            }
                        }
                        if (vertical) {
                            lp.height = (currentHeightDp * density).toInt()
                        }
                        frame.layoutParams = lp
                        updateWidgetHostSize(hostView, currentWidthDp, currentHeightDp)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                        val persistedWidth = if (currentWidthDp >= maxWidthDp - 4) -1 else currentWidthDp
                        saveWidgetSize(item.appWidgetId, persistedWidth, currentHeightDp)
                        true
                    }
                    else -> false
                }
            }
            return hitTarget
        }

        if (canResizeV) {
            frame.addView(makeHandleView(28, 5, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, horizontal = false, vertical = true))
        }
        if (canResizeH) {
            frame.addView(makeHandleView(5, 28, Gravity.END or Gravity.CENTER_VERTICAL, horizontal = true, vertical = false))
        }
        if (canResizeH && canResizeV) {
            frame.addView(makeHandleView(12, 12, Gravity.BOTTOM or Gravity.END, horizontal = true, vertical = true))
        }
    }

    private fun updateWidgetHostSize(hostView: AppWidgetHostView, widthDp: Int, heightDp: Int) {
        val options = buildSizeOptionsBundle(widthDp, heightDp)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            hostView.updateAppWidgetSize(options, listOf(SizeF(widthDp.toFloat(), heightDp.toFloat())))
        } else {
            @Suppress("DEPRECATION")
            hostView.updateAppWidgetSize(options, widthDp, heightDp, widthDp, heightDp)
        }
    }

    private fun buildSizeOptionsBundle(widthDp: Int, heightDp: Int): Bundle {
        return Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, widthDp)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, widthDp)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, heightDp)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, heightDp)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                putParcelableArrayList(
                    AppWidgetManager.OPTION_APPWIDGET_SIZES,
                    arrayListOf(SizeF(widthDp.toFloat(), heightDp.toFloat()))
                )
            }
        }
    }

    private fun computeDefaultHeightDp(info: AppWidgetProviderInfo): Int {
        val density = activity.resources.displayMetrics.density
        val minHeightDp = (info.minHeight / density).toInt()
        val cellBasedDp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.targetCellHeight > 0) {
            info.targetCellHeight * 76
        } else {
            minHeightDp
        }
        return maxOf(minHeightDp, cellBasedDp, 110).coerceIn(MIN_WIDGET_HEIGHT_DP, 360)
    }

    private fun makeActionChip(label: String, onClick: () -> Unit): TextView {
        val density = activity.resources.displayMetrics.density
        return TextView(activity).apply {
            text = label
            setTextColor(resolveThemeColor(R.attr.primaryTextColor))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
            val ripple = TypedValue()
            if (activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
                setBackgroundResource(ripple.resourceId)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun computeMaxContainerWidthDp(): Int {
        val screenWidthDp = activity.resources.configuration.screenWidthDp
        val cappedWidthDp = if (screenWidthDp > 680) 680 else screenWidthDp
        return (cappedWidthDp - 48).coerceAtLeast(220)
    }

    private fun startAddWidgetFlow(provider: AppWidgetProviderInfo) {
        val appWidgetId = try {
            appWidgetHost.allocateAppWidgetId()
        } catch (e: Exception) {
            Toast.makeText(activity, "Could not allocate widget", Toast.LENGTH_SHORT).show()
            return
        }

        pendingAppWidgetId = appWidgetId
        pendingProvider = provider

        val widthDp = computeMaxContainerWidthDp()
        val heightDp = computeDefaultHeightDp(provider)
        val bindOptions = buildSizeOptionsBundle(widthDp, heightDp)

        val allowed = try {
            appWidgetManager.bindAppWidgetIdIfAllowed(appWidgetId, provider.profile, provider.provider, bindOptions)
        } catch (e: Exception) {
            false
        }

        if (allowed) {
            launchConfigureOrFinalize(appWidgetId, provider)
        } else {
            val bindIntent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider.provider)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, provider.profile)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_OPTIONS, bindOptions)
            }
            try {
                bindLauncher.launch(bindIntent)
            } catch (e: Exception) {
                deleteWidgetIdSafely(appWidgetId)
                clearPendingWidget()
                Toast.makeText(activity, "Widget binding not supported on this device", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun launchConfigureOrFinalize(appWidgetId: Int, provider: AppWidgetProviderInfo) {
        if (provider.configure != null) {
            try {
                appWidgetHost.startAppWidgetConfigureActivityForResult(
                    activity,
                    appWidgetId,
                    0,
                    REQUEST_CONFIGURE_WIDGET,
                    null
                )
                return
            } catch (e: Exception) {
                // Fall through and finalize if configuration launch fails
            }
        }
        finalizeWidgetAddition(appWidgetId, provider)
        clearPendingWidget()
    }

    private fun reconfigureWidget(appWidgetId: Int) {
        try {
            appWidgetHost.startAppWidgetConfigureActivityForResult(
                activity,
                appWidgetId,
                0,
                REQUEST_CONFIGURE_WIDGET,
                null
            )
        } catch (e: Exception) {
            Toast.makeText(activity, "Unable to configure widget", Toast.LENGTH_SHORT).show()
        }
    }

    private fun finalizeWidgetAddition(appWidgetId: Int, info: AppWidgetProviderInfo?) {
        val current = prefs.getHostedWidgets().toMutableList()
        val defaultHeight = if (info != null) computeDefaultHeightDp(info) else 180
        if (current.none { it.appWidgetId == appWidgetId }) {
            current.add(Prefs.HostedWidgetItem(appWidgetId, widthDp = -1, heightDp = defaultHeight))
            prefs.saveHostedWidgets(current)
        }
        renderWidgets()
    }

    private fun saveWidgetSize(appWidgetId: Int, widthDp: Int, heightDp: Int) {
        val updated = prefs.getHostedWidgets().map {
            if (it.appWidgetId == appWidgetId) {
                it.copy(widthDp = widthDp, heightDp = heightDp)
            } else {
                it
            }
        }
        prefs.saveHostedWidgets(updated)
    }

    private fun moveWidget(fromIndex: Int, toIndex: Int) {
        val current = prefs.getHostedWidgets().toMutableList()
        if (fromIndex !in current.indices || toIndex !in current.indices) return
        val item = current.removeAt(fromIndex)
        current.add(toIndex, item)
        prefs.saveHostedWidgets(current)
        renderWidgets()
    }

    private fun removeWidget(appWidgetId: Int) {
        val updated = prefs.getHostedWidgets().filterNot { it.appWidgetId == appWidgetId }
        prefs.saveHostedWidgets(updated)
        deleteWidgetIdSafely(appWidgetId)
        renderWidgets()
    }

    private fun deleteWidgetIdSafely(appWidgetId: Int) {
        try {
            appWidgetHost.deleteAppWidgetId(appWidgetId)
        } catch (e: Exception) {
            // Ignored
        }
    }

    private fun clearPendingWidget() {
        pendingAppWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        pendingProvider = null
    }

    private fun loadSortedWidgetProviders(): List<WidgetProviderEntry> {
        val pm = activity.packageManager
        val providers = appWidgetManager.installedProviders ?: emptyList()
        val entries = ArrayList<WidgetProviderEntry>(providers.size)

        for (info in providers) {
            val pkg = info.provider?.packageName ?: continue
            val appName = try {
                val appInfo = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(appInfo).toString()
            } catch (e: PackageManager.NameNotFoundException) {
                pkg
            }
            val widgetLabel = try {
                info.loadLabel(pm).toString().ifBlank { appName }
            } catch (e: Exception) {
                appName
            }
            entries.add(WidgetProviderEntry(info, appName, widgetLabel))
        }

        return entries.sortedWith(
            compareBy<WidgetProviderEntry> { it.appName.lowercase() }
                .thenBy { it.widgetLabel.lowercase() }
        )
    }

    private fun resolveThemeColor(attrId: Int): Int {
        val tv = TypedValue()
        activity.theme.resolveAttribute(attrId, tv, true)
        return tv.data
    }

    private data class WidgetProviderEntry(
        val info: AppWidgetProviderInfo,
        val appName: String,
        val widgetLabel: String
    )

    private class WidgetProviderAdapter(
        private val activity: AppCompatActivity,
        private val onSelect: (WidgetProviderEntry) -> Unit
    ) : RecyclerView.Adapter<WidgetProviderAdapter.ViewHolder>() {

        private var allItems: List<WidgetProviderEntry> = emptyList()
        private var filteredItems: List<WidgetProviderEntry> = emptyList()
        private var query: String = ""

        fun submitList(items: List<WidgetProviderEntry>) {
            allItems = items
            applyFilter()
        }

        fun filter(newQuery: String) {
            query = newQuery.trim().lowercase()
            applyFilter()
        }

        private fun applyFilter() {
            filteredItems = if (query.isEmpty()) {
                allItems
            } else {
                allItems.filter {
                    it.appName.lowercase().contains(query) ||
                        it.widgetLabel.lowercase().contains(query)
                }
            }
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val density = parent.context.resources.displayMetrics.density
            val container = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    val m = (16 * density).toInt()
                    setMargins(m, (8 * density).toInt(), m, (12 * density).toInt())
                }
                val bgTyped = TypedValue()
                if (parent.context.theme.resolveAttribute(R.attr.searchBackground, bgTyped, true)) {
                    setBackgroundResource(bgTyped.resourceId)
                }
                val p = (12 * density).toInt()
                setPadding(p, p, p, p)
            }

            val previewContainer = FrameLayout(parent.context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (150 * density).toInt()
                )
            }

            val previewImage = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }

            val caption = TextView(parent.context).apply {
                val tv = TypedValue()
                if (parent.context.theme.resolveAttribute(R.attr.secondaryTextColor, tv, true)) {
                    setTextColor(tv.data)
                }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, (8 * density).toInt(), 0, 0)
            }

            container.addView(previewContainer)
            container.addView(caption)
            return ViewHolder(container, previewContainer, previewImage, caption)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = filteredItems[position]
            val info = item.info
            val densityDpi = activity.resources.displayMetrics.densityDpi

            holder.previewContainer.removeAllViews()
            var renderedLayout = false

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.previewLayout != 0) {
                try {
                    val remotePreview = RemoteViews(info.provider.packageName, info.previewLayout)
                    val inflated = remotePreview.apply(activity, holder.previewContainer)
                    holder.previewContainer.addView(
                        inflated,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            Gravity.CENTER
                        )
                    )
                    renderedLayout = true
                } catch (e: Exception) {
                    renderedLayout = false
                }
            }

            if (!renderedLayout) {
                val drawable = try {
                    info.loadPreviewImage(activity, densityDpi)
                        ?: info.loadIcon(activity, densityDpi)
                } catch (e: Exception) {
                    null
                }
                holder.previewImage.setImageDrawable(drawable)
                holder.previewContainer.addView(holder.previewImage)
            }

            holder.caption.text = if (item.widgetLabel.equals(item.appName, ignoreCase = true)) {
                item.widgetLabel
            } else {
                "${item.appName} • ${item.widgetLabel}"
            }
            holder.itemView.setOnClickListener { onSelect(item) }
        }

        override fun getItemCount(): Int = filteredItems.size

        class ViewHolder(
            view: View,
            val previewContainer: FrameLayout,
            val previewImage: ImageView,
            val caption: TextView
        ) : RecyclerView.ViewHolder(view)
    }
}
