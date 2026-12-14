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
import android.util.Log
import android.util.SizeF
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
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
 * Supports:
 * - Two-step widget picker (App list -> visual widget previews for the selected app)
 * - Side-by-side multi-widget rows when widgets are resized to fit together
 * - Interactive drag-to-resize handles on both left/right sides, bottom, and bottom corners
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
        private const val MIN_WIDGET_WIDTH_DP = 100
        private const val MIN_WIDGET_HEIGHT_DP = 72
        private const val MAX_WIDGET_HEIGHT_DP = 560
        private const val ROW_GAP_DP = 12
    }

    private val appWidgetManager: AppWidgetManager = AppWidgetManager.getInstance(activity)
    private val appWidgetHost: AppWidgetHost = object : AppWidgetHost(activity, APPWIDGET_HOST_ID) {
        override fun onCreateView(
            context: android.content.Context,
            appWidgetId: Int,
            appWidget: AppWidgetProviderInfo?
        ): AppWidgetHostView {
            return object : AppWidgetHostView(context) {
                override fun updateAppWidget(remoteViews: RemoteViews?) {
                    try {
                        super.updateAppWidget(remoteViews)
                    } catch (e: Exception) {
                        Log.e("WidgetShelf", "Failed updating widget $appWidgetId (${appWidget?.provider})", e)
                    }
                }
            }
        }
    }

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

    fun isInEditMode(): Boolean = isEditMode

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

        var selectedGroup: WidgetAppGroup? = null
        var allGroups: List<WidgetAppGroup> = emptyList()

        val appAdapter = WidgetAppGroupAdapter { group ->
            selectedGroup = group
            pickerBinding.tvPickerTitle.text = group.appName
            pickerBinding.btnClearOption.isVisible = true
            pickerBinding.btnClearOption.text = activity.getString(R.string.back_to_apps)
            pickerBinding.etPickerSearch.setText("")
            pickerBinding.etPickerSearch.hint = activity.getString(R.string.search_widgets_hint)

            val previewAdapter = WidgetProviderAdapter(activity) { entry ->
                dialog.dismiss()
                startAddWidgetFlow(entry.info)
            }
            previewAdapter.submitList(group.widgets)
            pickerBinding.rvPickerApps.adapter = previewAdapter
        }

        fun showAppsList() {
            selectedGroup = null
            pickerBinding.tvPickerTitle.text = activity.getString(R.string.title_widgets)
            pickerBinding.btnClearOption.isVisible = false
            pickerBinding.etPickerSearch.setText("")
            pickerBinding.etPickerSearch.hint = activity.getString(R.string.search_hint)
            appAdapter.submitList(allGroups)
            pickerBinding.rvPickerApps.adapter = appAdapter
        }

        pickerBinding.btnClearOption.setOnClickListener {
            showAppsList()
        }

        pickerBinding.rvPickerApps.apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = appAdapter
            setHasFixedSize(false)
        }

        pickerBinding.etPickerSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString().orEmpty()
                val activeAdapter = pickerBinding.rvPickerApps.adapter
                if (activeAdapter is WidgetAppGroupAdapter) {
                    activeAdapter.filter(query)
                } else if (activeAdapter is WidgetProviderAdapter) {
                    activeAdapter.filter(query)
                }
            }
        })

        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && selectedGroup != null) {
                showAppsList()
                true
            } else {
                false
            }
        }

        showAppsList()
        dialog.setOnDismissListener { onDialogChanged(null) }
        onDialogChanged(dialog)
        InsetsUtils.showDialogPreservingStatusBar(dialog, prefs.hideStatusBar)

        appRepo.executeInBackground {
            val grouped = loadGroupedWidgetProviders()
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed && dialog.isShowing) {
                    allGroups = grouped
                    if (selectedGroup == null) {
                        appAdapter.submitList(grouped)
                    }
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
        if (!hasWidgets) return

        val density = activity.resources.displayMetrics.density
        val rowGapPx = (ROW_GAP_DP * density).toInt()
        val maxContainerWidthDp = computeMaxContainerWidthDp()

        data class PreparedWidget(
            val item: Prefs.HostedWidgetItem,
            val info: AppWidgetProviderInfo,
            val index: Int,
            val widthDp: Int,
            val heightDp: Int
        )

        val prepared = valid.mapIndexedNotNull { index, item ->
            val info = appWidgetManager.getAppWidgetInfo(item.appWidgetId) ?: return@mapIndexedNotNull null
            val widthDp = if (item.widthDp in MIN_WIDGET_WIDTH_DP..maxContainerWidthDp) {
                item.widthDp
            } else {
                maxContainerWidthDp
            }
            val heightDp = if (item.heightDp > 0) {
                item.heightDp.coerceIn(MIN_WIDGET_HEIGHT_DP, MAX_WIDGET_HEIGHT_DP)
            } else {
                computeDefaultHeightDp(info)
            }
            PreparedWidget(item, info, index, widthDp, heightDp)
        }

        // Pack consecutive widgets onto the same horizontal row whenever their widths + gap fit
        var currentRow: LinearLayout? = null
        var currentRowWidthDp = 0

        for (entry in prepared) {
            val fitsInCurrentRow = currentRow != null &&
                (currentRowWidthDp + ROW_GAP_DP + entry.widthDp <= maxContainerWidthDp)

            if (!fitsInCurrentRow) {
                currentRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP or Gravity.START
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = rowGapPx
                    }
                }
                widgetsListContainer.addView(currentRow)
                currentRowWidthDp = 0
            }

            val row = currentRow!!
            val isFirstInRow = row.childCount == 0
            val widgetView = buildWidgetItemView(
                item = entry.item,
                info = entry.info,
                index = entry.index,
                totalCount = prepared.size,
                resolvedWidthDp = entry.widthDp,
                resolvedHeightDp = entry.heightDp,
                maxWidthDp = maxContainerWidthDp,
                startMarginPx = if (isFirstInRow) 0 else rowGapPx
            )
            row.addView(widgetView)
            currentRowWidthDp += (if (isFirstInRow) 0 else ROW_GAP_DP) + entry.widthDp
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildWidgetItemView(
        item: Prefs.HostedWidgetItem,
        info: AppWidgetProviderInfo,
        index: Int,
        totalCount: Int,
        resolvedWidthDp: Int,
        resolvedHeightDp: Int,
        maxWidthDp: Int,
        startMarginPx: Int
    ): View {
        val density = activity.resources.displayMetrics.density
        val isFullWidth = item.widthDp !in MIN_WIDGET_WIDTH_DP until (maxWidthDp - 4)
        val wrapperWidthPx = if (isFullWidth && startMarginPx == 0 && resolvedWidthDp >= maxWidthDp - 4) {
            ViewGroup.LayoutParams.MATCH_PARENT
        } else {
            (resolvedWidthDp * density).toInt()
        }

        val outerWrapper = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                wrapperWidthPx,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = startMarginPx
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
                    bottomMargin = (4 * density).toInt()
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
                controls.addView(makeActionChip("Config") {
                    reconfigureWidget(item.appWidgetId)
                })
            }
            controls.addView(makeActionChip("✕") {
                removeWidget(item.appWidgetId)
            })
            outerWrapper.addView(controls)
        }

        val heightPx = (resolvedHeightDp * density).toInt()

        val frame = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                heightPx
            )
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
                val existingOpts = appWidgetManager.getAppWidgetOptions(item.appWidgetId)
                val curMinW = existingOpts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
                val curMinH = existingOpts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
                if (curMinW != resolvedWidthDp || curMinH != resolvedHeightDp) {
                    updateWidgetHostSize(this, resolvedWidthDp, resolvedHeightDp)
                }
            }
        } catch (e: Exception) {
            Log.e("WidgetShelf", "Failed creating widget view ${item.appWidgetId} (${info.provider})", e)
            null
        }

        if (hostView != null) {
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
                    if (ev.actionMasked == MotionEvent.ACTION_DOWN && hasScrollableDescendant(hostView)) {
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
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
                outerWrapper = outerWrapper,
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
        outerWrapper: LinearLayout,
        frame: FrameLayout,
        hostView: AppWidgetHostView,
        item: Prefs.HostedWidgetItem,
        info: AppWidgetProviderInfo,
        initialWidthDp: Int,
        initialHeightDp: Int,
        maxWidthDp: Int
    ) {
        val density = activity.resources.displayMetrics.density
        // Cap minimum width at half-row so two widgets can always be resized to sit side-by-side
        val halfRowMaxMin = ((maxWidthDp - ROW_GAP_DP) / 2).coerceAtLeast(MIN_WIDGET_WIDTH_DP)
        val minW = ((info.minResizeWidth / density).toInt()).coerceIn(MIN_WIDGET_WIDTH_DP, halfRowMaxMin)
        val minH = ((info.minResizeHeight / density).toInt()).coerceIn(MIN_WIDGET_HEIGHT_DP, MAX_WIDGET_HEIGHT_DP)
        val handleColor = resolveThemeColor(R.attr.primaryTextColor)

        var currentWidthDp = initialWidthDp
        var currentHeightDp = initialHeightDp

        fun makeHandleView(
            pillWidthDp: Int,
            pillHeightDp: Int,
            gravity: Int,
            horizontalSign: Int, // -1 = left edge, +1 = right edge, 0 = none
            vertical: Boolean
        ): View {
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
                        (pillWidthDp * density).toInt(),
                        (pillHeightDp * density).toInt(),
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
                        if (horizontalSign != 0) {
                            currentWidthDp = (startW + dxDp * horizontalSign).coerceIn(minW, maxWidthDp)
                            val wLp = outerWrapper.layoutParams
                            wLp.width = if (currentWidthDp >= maxWidthDp - 4) {
                                ViewGroup.LayoutParams.MATCH_PARENT
                            } else {
                                (currentWidthDp * density).toInt()
                            }
                            outerWrapper.layoutParams = wLp
                        }
                        if (vertical) {
                            currentHeightDp = (startH + dyDp).coerceIn(minH, MAX_WIDGET_HEIGHT_DP)
                            val fLp = frame.layoutParams
                            fLp.height = (currentHeightDp * density).toInt()
                            frame.layoutParams = fLp
                        }
                        updateWidgetHostSize(hostView, currentWidthDp, currentHeightDp)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                        val persistedWidth = if (currentWidthDp >= maxWidthDp - 4) -1 else currentWidthDp
                        saveWidgetSize(item.appWidgetId, persistedWidth, currentHeightDp)
                        widgetsListContainer.post { renderWidgets() }
                        true
                    }
                    else -> false
                }
            }
            return hitTarget
        }

        // Left, Right, Bottom, Bottom-Left, and Bottom-Right handles
        frame.addView(makeHandleView(5, 28, Gravity.START or Gravity.CENTER_VERTICAL, horizontalSign = -1, vertical = false))
        frame.addView(makeHandleView(5, 28, Gravity.END or Gravity.CENTER_VERTICAL, horizontalSign = 1, vertical = false))
        frame.addView(makeHandleView(28, 5, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, horizontalSign = 0, vertical = true))
        frame.addView(makeHandleView(12, 12, Gravity.BOTTOM or Gravity.START, horizontalSign = -1, vertical = true))
        frame.addView(makeHandleView(12, 12, Gravity.BOTTOM or Gravity.END, horizontalSign = 1, vertical = true))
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
            setPadding((8 * density).toInt(), (4 * density).toInt(), (8 * density).toInt(), (4 * density).toInt())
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

    private fun hasScrollableDescendant(view: View): Boolean {
        if (view.canScrollVertically(1) || view.canScrollVertically(-1)) {
            return true
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (hasScrollableDescendant(view.getChildAt(i))) {
                    return true
                }
            }
        }
        return false
    }

    private fun launchConfigureOrFinalize(appWidgetId: Int, provider: AppWidgetProviderInfo) {
        val isOptionalConfig = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (provider.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL) != 0
        if (provider.configure != null && !isOptionalConfig) {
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

    private fun loadGroupedWidgetProviders(): List<WidgetAppGroup> {
        val pm = activity.packageManager
        val providers = appWidgetManager.installedProviders ?: emptyList()
        val byPackage = LinkedHashMap<String, MutableList<WidgetProviderEntry>>()
        val appNames = HashMap<String, String>()

        for (info in providers) {
            val pkg = info.provider?.packageName ?: continue
            val appName = appNames.getOrPut(pkg) {
                try {
                    val appInfo = pm.getApplicationInfo(pkg, 0)
                    pm.getApplicationLabel(appInfo).toString()
                } catch (e: PackageManager.NameNotFoundException) {
                    pkg
                }
            }
            val widgetLabel = try {
                info.loadLabel(pm).toString().ifBlank { appName }
            } catch (e: Exception) {
                appName
            }
            byPackage.getOrPut(pkg) { ArrayList() }
                .add(WidgetProviderEntry(info, appName, widgetLabel))
        }

        return byPackage.entries.map { (pkg, list) ->
            WidgetAppGroup(
                packageName = pkg,
                appName = appNames[pkg] ?: pkg,
                widgets = list.sortedBy { it.widgetLabel.lowercase() }
            )
        }.sortedBy { it.appName.lowercase() }
    }

    private fun resolveThemeColor(attrId: Int): Int {
        val tv = TypedValue()
        activity.theme.resolveAttribute(attrId, tv, true)
        return tv.data
    }

    private data class WidgetAppGroup(
        val packageName: String,
        val appName: String,
        val widgets: List<WidgetProviderEntry>
    )

    private data class WidgetProviderEntry(
        val info: AppWidgetProviderInfo,
        val appName: String,
        val widgetLabel: String
    )

    private class WidgetAppGroupAdapter(
        private val onSelect: (WidgetAppGroup) -> Unit
    ) : RecyclerView.Adapter<WidgetAppGroupAdapter.ViewHolder>() {

        private var allItems: List<WidgetAppGroup> = emptyList()
        private var filteredItems: List<WidgetAppGroup> = emptyList()
        private var query: String = ""

        fun submitList(items: List<WidgetAppGroup>) {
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
                allItems.filter { group ->
                    group.appName.lowercase().contains(query) ||
                        group.widgets.any { it.widgetLabel.lowercase().contains(query) }
                }
            }
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_app, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val group = filteredItems[position]
            val count = group.widgets.size
            val suffix = if (count == 1) "1 widget" else "$count widgets"
            holder.tvName.text = "${group.appName}  ($suffix)"
            holder.itemView.setOnClickListener { onSelect(group) }
        }

        override fun getItemCount(): Int = filteredItems.size

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvName: TextView = view.findViewById(R.id.tvAppName)
        }
    }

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
                } catch (t: Throwable) {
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

            holder.caption.text = item.widgetLabel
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
