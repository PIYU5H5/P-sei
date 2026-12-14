package com.shoki.launcher.ui

import android.app.Activity
import android.app.Dialog
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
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
 * Supports system and third-party app widgets, binding, configuration, resizing, reordering,
 * and removal in a calm, distraction-free vertical stack.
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
    }

    private val appWidgetManager: AppWidgetManager = AppWidgetManager.getInstance(activity)
    private val appWidgetHost: AppWidgetHost = AppWidgetHost(activity.applicationContext, APPWIDGET_HOST_ID)

    private var pendingAppWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var pendingProvider: AppWidgetProviderInfo? = null
    private var isEditMode: Boolean = false

    fun onStart() {
        try {
            appWidgetHost.startListening()
        } catch (e: Exception) {
            // Defensive: some OEMs restrict background host listening
        }
    }

    fun onStop() {
        try {
            appWidgetHost.stopListening()
        } catch (e: Exception) {
            // Ignored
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
            finalizeWidgetAddition(widgetId)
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

        val adapter = WidgetProviderAdapter { entry ->
            dialog.dismiss()
            startAddWidgetFlow(entry.info)
        }

        pickerBinding.rvPickerApps.apply {
            layoutManager = LinearLayoutManager(activity)
            this.adapter = adapter
            setHasFixedSize(true)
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
        val cardPadPx = (10 * density).toInt()
        val cardWidthDp = computeCardWidthDp()

        valid.forEachIndexed { index, item ->
            val info = appWidgetManager.getAppWidgetInfo(item.appWidgetId) ?: return@forEachIndexed
            val card = buildWidgetCard(
                item = item,
                info = info,
                index = index,
                totalCount = valid.size,
                cardWidthDp = cardWidthDp,
                cardPadPx = cardPadPx,
                bottomMarginPx = if (index < valid.lastIndex) cardGapPx else 0
            )
            widgetsListContainer.addView(card)
        }
    }

    private fun buildWidgetCard(
        item: Prefs.HostedWidgetItem,
        info: AppWidgetProviderInfo,
        index: Int,
        totalCount: Int,
        cardWidthDp: Int,
        cardPadPx: Int,
        bottomMarginPx: Int
    ): View {
        val density = activity.resources.displayMetrics.density
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val bgTyped = TypedValue()
            if (activity.theme.resolveAttribute(R.attr.searchBackground, bgTyped, true)) {
                setBackgroundResource(bgTyped.resourceId)
            }
            setPadding(cardPadPx, cardPadPx, cardPadPx, cardPadPx)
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
                gravity = Gravity.CENTER_VERTICAL
                setPadding((4 * density).toInt(), 0, (4 * density).toInt(), (8 * density).toInt())
            }

            val labelTv = TextView(activity).apply {
                text = info.loadLabel(activity.packageManager)
                setTextColor(resolveThemeColor(R.attr.secondaryTextColor))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            controls.addView(labelTv)

            val sizeLabel = when (item.heightMode) {
                Prefs.WIDGET_HEIGHT_SMALL -> "Size: S"
                Prefs.WIDGET_HEIGHT_TALL -> "Size: L"
                else -> "Size: M"
            }
            controls.addView(makeActionChip(sizeLabel) {
                cycleWidgetHeight(item.appWidgetId)
            })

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
            controls.addView(makeActionChip("Remove") {
                removeWidget(item.appWidgetId)
            })

            card.addView(controls)
        }

        val heightDp = when (item.heightMode) {
            Prefs.WIDGET_HEIGHT_SMALL -> 120
            Prefs.WIDGET_HEIGHT_TALL -> 320
            else -> 200
        }
        val heightPx = (heightDp * density).toInt()

        val hostContainer = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                heightPx
            )
        }

        try {
            val hostView = appWidgetHost.createView(activity.applicationContext, item.appWidgetId, info)
            hostView.setAppWidget(item.appWidgetId, info)
            hostView.updateAppWidgetSize(
                Bundle.EMPTY,
                cardWidthDp,
                heightDp,
                cardWidthDp,
                heightDp
            )
            hostContainer.addView(
                hostView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        } catch (e: Exception) {
            val errorTv = TextView(activity).apply {
                text = "Unable to load widget"
                gravity = Gravity.CENTER
                setTextColor(resolveThemeColor(R.attr.secondaryTextColor))
            }
            hostContainer.addView(errorTv)
        }

        card.addView(hostContainer)
        return card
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

    private fun computeCardWidthDp(): Int {
        val screenWidthDp = activity.resources.configuration.screenWidthDp
        val cappedWidthDp = if (screenWidthDp > 680) 680 else screenWidthDp
        return (cappedWidthDp - 64).coerceAtLeast(220)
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

        val allowed = try {
            appWidgetManager.bindAppWidgetIdIfAllowed(appWidgetId, provider.profile, provider.provider, null)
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
        finalizeWidgetAddition(appWidgetId)
        clearPendingWidget()
    }

    private fun finalizeWidgetAddition(appWidgetId: Int) {
        val current = prefs.getHostedWidgets().toMutableList()
        if (current.none { it.appWidgetId == appWidgetId }) {
            current.add(Prefs.HostedWidgetItem(appWidgetId, Prefs.WIDGET_HEIGHT_MEDIUM))
            prefs.saveHostedWidgets(current)
        }
        renderWidgets()
    }

    private fun cycleWidgetHeight(appWidgetId: Int) {
        val updated = prefs.getHostedWidgets().map {
            if (it.appWidgetId == appWidgetId) {
                val nextMode = when (it.heightMode) {
                    Prefs.WIDGET_HEIGHT_SMALL -> Prefs.WIDGET_HEIGHT_MEDIUM
                    Prefs.WIDGET_HEIGHT_MEDIUM -> Prefs.WIDGET_HEIGHT_TALL
                    else -> Prefs.WIDGET_HEIGHT_SMALL
                }
                it.copy(heightMode = nextMode)
            } else {
                it
            }
        }
        prefs.saveHostedWidgets(updated)
        renderWidgets()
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
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_app, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = filteredItems[position]
            holder.tvName.text = if (item.widgetLabel.equals(item.appName, ignoreCase = true)) {
                item.widgetLabel
            } else {
                "${item.appName} • ${item.widgetLabel}"
            }
            holder.itemView.setOnClickListener { onSelect(item) }
        }

        override fun getItemCount(): Int = filteredItems.size

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvName: TextView = view.findViewById(R.id.tvAppName)
        }
    }
}
