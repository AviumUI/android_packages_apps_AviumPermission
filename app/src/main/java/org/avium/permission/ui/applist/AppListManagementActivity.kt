/*
 * Copyright (C) 2026 The AviumUI Project
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software distributed under
 * the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS
 * OF ANY KIND, either express or implied. See the License for the specific language
 * governing permissions and limitations under the License.
 */
package org.avium.permission.ui.applist

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.text.format.DateUtils
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.avium.app.AppListAccessManager
import org.avium.permission.R
import org.avium.permission.ui.clipboard.ClipboardProfileHelper
import org.avium.permission.ui.compose.AviumPermissionTheme
import org.avium.permission.ui.compose.DrawableImage
import org.avium.permission.ui.compose.HideNonSystemOverlaysInDialog
import org.avium.permission.ui.compose.PermissionSettingsScaffold
import org.avium.permission.ui.compose.SettingsCardGroup
import org.avium.permission.ui.compose.SettingsCardPosition
import org.avium.permission.ui.compose.SettingsChevronIcon
import org.avium.permission.ui.compose.SettingsLoadingIndicator
import org.avium.permission.ui.compose.SettingsPreferenceItem
import org.avium.permission.ui.compose.SettingsSearchBar
import org.avium.permission.ui.compose.SettingsSectionHeader
import org.avium.permission.ui.compose.SettingsSwitchItem
import org.avium.permission.ui.compose.animateSettingsItem
import org.avium.permission.ui.compose.cardPositionFor
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.text.Collator
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

class AppListManagementActivity : ComponentActivity() {

    private data class AttemptSnapshot(
        val lastTs: Long = 0L,
        val count: Int = 0,
        val lastApi: String = "",
        val mode: Int = AppListAccessManager.MODE_FILTERED,
    )

    private data class ManagedAppRow(
        val userId: Int,
        val spaceLabel: String?,
        val isClone: Boolean,
        val isPrivate: Boolean,
        val packageName: String,
        val label: String,
        val icon: Drawable,
        val mode: Int,
        val attemptCount: Int,
        val lastAttemptTs: Long,
        val lastAttemptApi: String,
    ) {
        val key: String get() = ClipboardProfileHelper.appKey(userId, packageName)
    }

    private data class LoadedState(
        val apps: List<ManagedAppRow>,
        val hasCloneApps: Boolean,
        val hasPrivateApps: Boolean,
        val accessControlEnabled: Boolean,
        val lineageHideEnabled: Boolean,
        val loggingEnabled: Boolean,
        val totalLogCount: Int,
    )

    private enum class AppFilter {
        ALL,
        ATTEMPTED,
        FILTERED,
        ALLOW_ALL,
        DENY,
        CLONE,
        PRIVATE,
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var generation = 0
    private var resumed = false
    private var receiverRegistered = false
    private var profileReceiverRegistered = false

    private var query by mutableStateOf("")
    private var appFilter by mutableStateOf(AppFilter.ALL)
    private var loading by mutableStateOf(false)
    private var loadedState by mutableStateOf<LoadedState?>(null)
    private var selectedApp by mutableStateOf<ManagedAppRow?>(null)

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (resumed) refresh()
        }
    }

    private val profileReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            loadedState = null
            selectedApp = null
            if (resumed) refresh()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        title = getString(R.string.app_list_title)
        window.addSystemFlags(WindowManager.LayoutParams.SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS)
        query = savedInstanceState?.getString("query").orEmpty()
        appFilter = savedInstanceState?.getString("appFilter")
            ?.let { name -> AppFilter.entries.firstOrNull { it.name == name } }
            ?: AppFilter.ALL

        setContent {
            AviumPermissionTheme {
                AppListManagementScreen(
                    query = query,
                    filter = appFilter,
                    loading = loading,
                    state = loadedState,
                    selectedApp = selectedApp,
                    onBack = { finish() },
                    onQueryChange = { query = it },
                    onFilterChange = { appFilter = it },
                    onClearFilters = {
                        query = ""
                        appFilter = AppFilter.ALL
                    },
                    onToggleAccessControl = { enabled -> updateAppListAccessEnabled(enabled) },
                    onToggleLineageHide = { enabled -> updateLineageHide(enabled) },
                    onToggleLogging = { enabled -> updateLoggingEnabled(enabled) },
                    onOpenLogs = { startActivity(Intent(this, AppListLogActivity::class.java)) },
                    onClickApp = { app -> selectedApp = app },
                    onDismissDialog = { selectedApp = null },
                    onSelectPolicy = { app, mode ->
                        selectedApp = null
                        updateAppPolicy(app, mode)
                    },
                    onRetry = { refresh() },
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("query", query)
        outState.putString("appFilter", appFilter.name)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        registerReceiver(
            packageReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            },
            Context.RECEIVER_EXPORTED,
        )
        receiverRegistered = true
        registerReceiver(
            profileReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_PROFILE_AVAILABLE)
                addAction(Intent.ACTION_PROFILE_UNAVAILABLE)
                addAction(Intent.ACTION_PROFILE_ACCESSIBLE)
                addAction(Intent.ACTION_PROFILE_INACCESSIBLE)
                addAction(Intent.ACTION_PROFILE_REMOVED)
            },
            Context.RECEIVER_EXPORTED,
        )
        profileReceiverRegistered = true
        refresh()
    }

    override fun onPause() {
        resumed = false
        generation++
        loadedState = null
        selectedApp = null
        if (receiverRegistered) {
            receiverRegistered = false
            try {
                unregisterReceiver(packageReceiver)
            } catch (_: IllegalArgumentException) {
            }
        }
        if (profileReceiverRegistered) {
            profileReceiverRegistered = false
            try {
                unregisterReceiver(profileReceiver)
            } catch (_: IllegalArgumentException) {
            }
        }
        super.onPause()
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    private fun runOnWorker(block: () -> Unit) {
        if (worker.isShutdown) return
        try {
            worker.execute(block)
        } catch (_: RejectedExecutionException) {
        }
    }

    private fun refresh() {
        if (!resumed) return
        val revision = ++generation
        val appContext = applicationContext
        loading = true
        runOnWorker {
            val next = try {
                loadState(appContext)
            } catch (_: RuntimeException) {
                null
            }
            mainHandler.post {
                if (!resumed || revision != generation) return@post
                loadedState = next
                selectedApp = if (next?.accessControlEnabled == false) {
                    null
                } else {
                    selectedApp?.let { current ->
                        next?.apps?.firstOrNull { it.key == current.key }
                    }
                }
                loading = false
            }
        }
    }

    private fun loadState(context: Context): LoadedState {
        val ownerId = ClipboardProfileHelper.ownerUserId(context)
        val profiles = ClipboardProfileHelper.activeProfiles(context)
        val manager = context.getSystemService(AppListAccessManager::class.java)
        val accessControlEnabled = try {
            manager?.isEnabled() ?: true
        } catch (_: RuntimeException) {
            true
        }
        val lineageHideEnabled = try {
            manager?.isLineageHideEnabled() ?: true
        } catch (_: RuntimeException) {
            true
        }
        val loggingEnabled = try {
            manager?.isLoggingEnabled(ownerId) ?: true
        } catch (_: RuntimeException) {
            true
        }

        val collator = Collator.getInstance()
        val hostPm = context.packageManager
        val rows = ArrayList<ManagedAppRow>()
        var totalLogs = 0

        for (profile in profiles) {
            val userId = profile.userId
            val userContext = try {
                if (userId == UserHandle.myUserId()) {
                    context
                } else {
                    context.createContextAsUser(profile.userHandle, 0)
                }
            } catch (_: RuntimeException) {
                continue
            }
            val pm = userContext.packageManager
            val rulesMap = parseRulesJson(
                try {
                    manager?.getAllRulesJson(userId).orEmpty()
                } catch (_: RuntimeException) {
                    ""
                },
            )
            val attemptedMap = parseAttemptedJson(
                try {
                    manager?.getAttemptedPackagesJson(userId).orEmpty()
                } catch (_: RuntimeException) {
                    ""
                },
            )
            totalLogs += countLogsJson(
                try {
                    manager?.getAccessLogsJson(userId).orEmpty()
                } catch (_: RuntimeException) {
                    ""
                },
            )
            val installed = try {
                pm.getInstalledApplications(0)
            } catch (_: RuntimeException) {
                emptyList()
            }

            for (app in installed) {
                if (!app.enabled) continue
                val isSys = (app.flags and
                    (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
                if (isSys) continue
                val exempt = try {
                    manager?.isCoreExemptPackage(app.packageName, userId) == true
                } catch (_: RuntimeException) {
                    false
                }
                if (exempt) continue

                val label = try {
                    app.loadLabel(pm).toString().ifBlank { app.packageName }
                } catch (_: RuntimeException) {
                    app.packageName
                }
                val rawIcon = try {
                    app.loadIcon(pm)
                } catch (_: RuntimeException) {
                    pm.defaultActivityIcon
                }
                val icon = try {
                    if (profile.spaceLabel != null) {
                        hostPm.getUserBadgedIcon(rawIcon, profile.userHandle)
                    } else {
                        rawIcon
                    }
                } catch (_: RuntimeException) {
                    rawIcon
                }
                val attempt = attemptedMap[app.packageName]
                val mode = normalizeMode(rulesMap[app.packageName] ?: AppListAccessManager.MODE_FILTERED)
                rows.add(
                    ManagedAppRow(
                        userId = userId,
                        spaceLabel = profile.spaceLabel,
                        isClone = profile.isClone,
                        isPrivate = profile.isPrivate,
                        packageName = app.packageName,
                        label = label,
                        icon = icon,
                        mode = mode,
                        attemptCount = attempt?.count ?: 0,
                        lastAttemptTs = attempt?.lastTs ?: 0L,
                        lastAttemptApi = attempt?.lastApi.orEmpty(),
                    ),
                )
            }
        }

        // Sort: attempted first (most recent first), then non-default rules, then alphabetical.
        rows.sortWith { a, b ->
            val aAttempted = a.attemptCount > 0
            val bAttempted = b.attemptCount > 0
            if (aAttempted != bAttempted) {
                return@sortWith if (aAttempted) -1 else 1
            }
            if (aAttempted && bAttempted) {
                val tsCmp = b.lastAttemptTs.compareTo(a.lastAttemptTs)
                if (tsCmp != 0) return@sortWith tsCmp
                val cntCmp = b.attemptCount.compareTo(a.attemptCount)
                if (cntCmp != 0) return@sortWith cntCmp
            }
            val aNonDefault = a.mode != AppListAccessManager.MODE_FILTERED
            val bNonDefault = b.mode != AppListAccessManager.MODE_FILTERED
            if (aNonDefault != bNonDefault) {
                return@sortWith if (aNonDefault) -1 else 1
            }
            val labelCmp = collator.compare(a.label, b.label)
            if (labelCmp != 0) labelCmp else a.userId.compareTo(b.userId)
        }

        return LoadedState(
            apps = rows,
            hasCloneApps = rows.any { it.isClone },
            hasPrivateApps = rows.any { it.isPrivate },
            accessControlEnabled = accessControlEnabled,
            lineageHideEnabled = lineageHideEnabled,
            loggingEnabled = loggingEnabled,
            totalLogCount = totalLogs,
        )
    }

    private fun normalizeMode(mode: Int): Int = when (mode) {
        AppListAccessManager.MODE_ALLOW_ALL,
        AppListAccessManager.MODE_DENY,
        AppListAccessManager.MODE_FILTERED,
        -> mode
        else -> AppListAccessManager.MODE_FILTERED
    }

    private fun parseRulesJson(raw: String): Map<String, Int> {
        val result = HashMap<String, Int>()
        if (raw.isBlank()) return result
        try {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val pkg = keys.next()
                result[pkg] = normalizeMode(root.optInt(pkg, AppListAccessManager.MODE_FILTERED))
            }
        } catch (_: JSONException) {
        }
        return result
    }

    private fun parseAttemptedJson(raw: String): Map<String, AttemptSnapshot> {
        val result = HashMap<String, AttemptSnapshot>()
        if (raw.isBlank()) return result
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val pkg = obj.optString("pkg")
                if (pkg.isBlank()) continue
                result[pkg] = AttemptSnapshot(
                    lastTs = obj.optLong("lastTs", 0L),
                    count = obj.optInt("count", 0),
                    lastApi = obj.optString("lastApi", ""),
                    mode = normalizeMode(obj.optInt("mode", AppListAccessManager.MODE_FILTERED)),
                )
            }
        } catch (_: JSONException) {
        }
        return result
    }

    private fun countLogsJson(raw: String): Int {
        if (raw.isBlank()) return 0
        return try {
            JSONArray(raw).length()
        } catch (_: JSONException) {
            0
        }
    }

    private fun updateAppListAccessEnabled(enabled: Boolean) {
        val appContext = applicationContext
        if (!enabled) {
            selectedApp = null
        }
        loadedState = loadedState?.copy(accessControlEnabled = enabled)
        runOnWorker {
            val ok = try {
                appContext.getSystemService(AppListAccessManager::class.java)
                    ?.setEnabled(enabled) == true
            } catch (_: RuntimeException) {
                false
            }
            mainHandler.post {
                if (!ok) {
                    Toast.makeText(appContext, R.string.app_list_save_failed, Toast.LENGTH_SHORT)
                        .show()
                }
                if (resumed) refresh()
            }
        }
    }

    private fun updateLineageHide(enabled: Boolean) {
        val appContext = applicationContext
        loadedState = loadedState?.copy(lineageHideEnabled = enabled)
        runOnWorker {
            val ok = try {
                appContext.getSystemService(AppListAccessManager::class.java)
                    ?.setLineageHideEnabled(enabled) == true
            } catch (_: RuntimeException) {
                false
            }
            mainHandler.post {
                if (!ok) {
                    Toast.makeText(appContext, R.string.app_list_save_failed, Toast.LENGTH_SHORT)
                        .show()
                }
                if (resumed) refresh()
            }
        }
    }

    private fun updateLoggingEnabled(enabled: Boolean) {
        val appContext = applicationContext
        val profiles = ClipboardProfileHelper.activeProfiles(appContext)
        loadedState = loadedState?.copy(loggingEnabled = enabled)
        runOnWorker {
            var allOk = true
            try {
                val manager = appContext.getSystemService(AppListAccessManager::class.java)
                if (manager == null) {
                    allOk = false
                } else {
                    for (profile in profiles) {
                        if (!manager.setLoggingEnabled(enabled, profile.userId)) {
                            allOk = false
                        }
                    }
                }
            } catch (_: RuntimeException) {
                allOk = false
            }
            mainHandler.post {
                if (!allOk) {
                    Toast.makeText(appContext, R.string.app_list_save_failed, Toast.LENGTH_SHORT)
                        .show()
                }
                if (resumed) refresh()
            }
        }
    }

    private fun updateAppPolicy(app: ManagedAppRow, mode: Int) {
        val normalized = normalizeMode(mode)
        if (app.mode == normalized) return
        val appContext = applicationContext
        loadedState = loadedState?.let { state ->
            state.copy(
                apps = state.apps.map { row ->
                    if (row.key == app.key) row.copy(mode = normalized) else row
                },
            )
        }
        runOnWorker {
            val ok = try {
                appContext.getSystemService(AppListAccessManager::class.java)
                    ?.setPolicy(app.packageName, normalized, app.userId) == true
            } catch (_: RuntimeException) {
                false
            }
            mainHandler.post {
                if (!ok) {
                    Toast.makeText(appContext, R.string.app_list_save_failed, Toast.LENGTH_SHORT)
                        .show()
                }
                if (resumed) refresh()
            }
        }
    }

    private fun matchesFilter(row: ManagedAppRow, filter: AppFilter): Boolean = when (filter) {
        AppFilter.ALL -> true
        AppFilter.ATTEMPTED -> row.attemptCount > 0
        AppFilter.FILTERED -> row.mode == AppListAccessManager.MODE_FILTERED
        AppFilter.ALLOW_ALL -> row.mode == AppListAccessManager.MODE_ALLOW_ALL
        AppFilter.DENY -> row.mode == AppListAccessManager.MODE_DENY
        AppFilter.CLONE -> row.isClone
        AppFilter.PRIVATE -> row.isPrivate
    }

    @Composable
    private fun modeLabel(mode: Int): String = stringResource(
        when (mode) {
            AppListAccessManager.MODE_ALLOW_ALL -> R.string.app_list_mode_allow_all
            AppListAccessManager.MODE_DENY -> R.string.app_list_mode_deny
            else -> R.string.app_list_mode_filtered
        },
    )

    private fun formatAttemptTime(context: Context, timestampMs: Long): String {
        if (timestampMs <= 0L) return ""
        val flags = if (DateUtils.isToday(timestampMs)) {
            DateUtils.FORMAT_SHOW_TIME
        } else {
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME
        }
        return DateUtils.formatDateTime(context, timestampMs, flags)
    }

    @Composable
    private fun AppListManagementScreen(
        query: String,
        filter: AppFilter,
        loading: Boolean,
        state: LoadedState?,
        selectedApp: ManagedAppRow?,
        onBack: () -> Unit,
        onQueryChange: (String) -> Unit,
        onFilterChange: (AppFilter) -> Unit,
        onClearFilters: () -> Unit,
        onToggleAccessControl: (Boolean) -> Unit,
        onToggleLineageHide: (Boolean) -> Unit,
        onToggleLogging: (Boolean) -> Unit,
        onOpenLogs: () -> Unit,
        onClickApp: (ManagedAppRow) -> Unit,
        onDismissDialog: () -> Unit,
        onSelectPolicy: (ManagedAppRow, Int) -> Unit,
        onRetry: () -> Unit,
    ) {
        val context = LocalContext.current
        val view = LocalView.current
        val trimmedQuery = query.trim()

        val filterCounts = remember(state) {
            val all = state?.apps.orEmpty()
            mapOf(
                AppFilter.ALL to all.size,
                AppFilter.ATTEMPTED to all.count { it.attemptCount > 0 },
                AppFilter.FILTERED to all.count { it.mode == AppListAccessManager.MODE_FILTERED },
                AppFilter.ALLOW_ALL to all.count { it.mode == AppListAccessManager.MODE_ALLOW_ALL },
                AppFilter.DENY to all.count { it.mode == AppListAccessManager.MODE_DENY },
                AppFilter.CLONE to all.count { it.isClone },
                AppFilter.PRIVATE to all.count { it.isPrivate },
            )
        }
        val activeFilter = when {
            filter == AppFilter.CLONE && state?.hasCloneApps != true -> AppFilter.ALL
            filter == AppFilter.PRIVATE && state?.hasPrivateApps != true -> AppFilter.ALL
            else -> filter
        }
        val visibleApps = remember(state, trimmedQuery, activeFilter) {
            val all = state?.apps.orEmpty()
            all.filter { app ->
                val matchesQuery = trimmedQuery.isEmpty() ||
                    app.label.contains(trimmedQuery, ignoreCase = true) ||
                    app.packageName.contains(trimmedQuery, ignoreCase = true) ||
                    (app.spaceLabel?.contains(trimmedQuery, ignoreCase = true) == true)
                matchesQuery && matchesFilter(app, activeFilter)
            }
        }
        val hasActiveFilter = trimmedQuery.isNotEmpty() || activeFilter != AppFilter.ALL
        val accessControlEnabled = state?.accessControlEnabled ?: true
        val displayedApps = if (accessControlEnabled) visibleApps else state?.apps.orEmpty()

        PermissionSettingsScaffold(
            title = stringResource(R.string.app_list_title),
            onBack = onBack,
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp),
            ) {
                item(key = "master_switch") {
                    SettingsCardGroup {
                        SettingsSwitchItem(
                            title = stringResource(R.string.app_list_master_switch_title),
                            summary = stringResource(R.string.app_list_master_switch_summary),
                            checked = accessControlEnabled,
                            position = SettingsCardPosition.Single,
                            onCheckedChange = onToggleAccessControl,
                        )
                    }
                }

                item(key = "general_header") {
                    SettingsSectionHeader(title = stringResource(R.string.app_list_general_section))
                }
                item(key = "general_cards") {
                    val lineageHide = state?.lineageHideEnabled ?: true
                    val logEnabled = state?.loggingEnabled ?: true
                    val logCount = state?.totalLogCount ?: 0
                    SettingsCardGroup {
                        SettingsSwitchItem(
                            title = stringResource(R.string.app_list_hide_lineage_title),
                            summary = stringResource(R.string.app_list_hide_lineage_summary),
                            checked = lineageHide,
                            position = SettingsCardPosition.First,
                            onCheckedChange = onToggleLineageHide,
                        )
                        SettingsSwitchItem(
                            title = stringResource(R.string.app_list_logging_title),
                            summary = stringResource(R.string.app_list_logging_summary),
                            checked = logEnabled,
                            position = SettingsCardPosition.Middle,
                            enabled = accessControlEnabled,
                            onCheckedChange = onToggleLogging,
                        )
                        SettingsPreferenceItem(
                            title = stringResource(R.string.app_list_view_logs_title),
                            summary = if (logCount > 0) {
                                stringResource(R.string.app_list_view_logs_summary_count, logCount)
                            } else {
                                stringResource(R.string.app_list_view_logs_summary_empty)
                            },
                            position = SettingsCardPosition.Last,
                            onClick = onOpenLogs,
                            trailing = { SettingsChevronIcon() },
                        )
                    }
                }

                if (accessControlEnabled) {
                    item(key = "search_bar") {
                        SettingsSearchBar(
                            query = query,
                            onQueryChange = onQueryChange,
                            placeholder = stringResource(R.string.app_list_filter_hint),
                            modifier = Modifier.padding(
                                start = 16.dp,
                                end = 16.dp,
                                top = 14.dp,
                                bottom = 6.dp,
                            ),
                        )
                    }
                }

                if (accessControlEnabled && state != null && state.apps.isNotEmpty()) {
                    item(key = "filter_chips") {
                        val chipOptions = buildList {
                            add(AppFilter.ALL to stringResource(R.string.app_list_filter_all))
                            add(AppFilter.ATTEMPTED to stringResource(R.string.app_list_filter_attempted))
                            add(AppFilter.FILTERED to stringResource(R.string.app_list_filter_filtered))
                            add(AppFilter.ALLOW_ALL to stringResource(R.string.app_list_filter_allow_all))
                            add(AppFilter.DENY to stringResource(R.string.app_list_filter_deny))
                            if (state.hasCloneApps) {
                                add(AppFilter.CLONE to stringResource(R.string.profile_clone))
                            }
                            if (state.hasPrivateApps) {
                                add(AppFilter.PRIVATE to stringResource(R.string.profile_private))
                            }
                        }
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(items = chipOptions, key = { it.first.name }) { (chipFilter, label) ->
                                val selected = activeFilter == chipFilter
                                val count = filterCounts[chipFilter] ?: 0
                                val showCount = count > 0 ||
                                    chipFilter == AppFilter.ALL ||
                                    chipFilter == AppFilter.ATTEMPTED
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        if (!selected) {
                                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                            onFilterChange(chipFilter)
                                        }
                                    },
                                    leadingIcon = if (selected) {
                                        {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    label = {
                                        Text(text = if (showCount) "$label ($count)" else label)
                                    },
                                )
                            }
                        }
                    }
                }

                item(key = "apps_header") {
                    SettingsSectionHeader(
                        title = if (state != null) {
                            stringResource(R.string.app_list_apps_section_count, displayedApps.size)
                        } else {
                            stringResource(R.string.app_list_apps_section)
                        },
                    )
                }

                if (state != null && !accessControlEnabled) {
                    item(key = "access_control_disabled_banner") {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.app_list_disabled_banner),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }

                if (loading && state == null) {
                    item(key = "loading") {
                        SettingsCardGroup {
                            SettingsPreferenceItem(
                                title = stringResource(R.string.app_list_loading),
                                position = SettingsCardPosition.Single,
                                trailing = { SettingsLoadingIndicator() },
                            )
                        }
                    }
                } else if (state == null) {
                    item(key = "load_failed") {
                        SettingsCardGroup {
                            SettingsPreferenceItem(
                                title = stringResource(R.string.app_list_load_failed),
                                position = SettingsCardPosition.Single,
                                onClick = onRetry,
                            )
                        }
                    }
                } else if (displayedApps.isEmpty()) {
                    item(key = "empty") {
                        SettingsCardGroup {
                            SettingsPreferenceItem(
                                title = stringResource(R.string.app_list_empty),
                                position = SettingsCardPosition.Single,
                                trailing = if (accessControlEnabled && hasActiveFilter) {
                                    {
                                        TextButton(onClick = onClearFilters) {
                                            Text(stringResource(R.string.app_list_filter_clear))
                                        }
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                } else {
                    itemsIndexed(
                        items = displayedApps,
                        key = { _, app -> app.key },
                    ) { index, app ->
                        val title = if (!app.spaceLabel.isNullOrBlank()) {
                            "${app.label} · ${app.spaceLabel}"
                        } else {
                            app.label
                        }
                        val modeText = modeLabel(app.mode)
                        val summary = if (app.attemptCount > 0) {
                            val timeText = formatAttemptTime(context, app.lastAttemptTs)
                            val attemptLine = stringResource(
                                R.string.app_list_attempt_summary,
                                app.attemptCount,
                                timeText,
                            )
                            "$modeText\n$attemptLine"
                        } else {
                            modeText
                        }
                        Box(
                            modifier = animateSettingsItem(
                                Modifier.padding(
                                    start = 16.dp,
                                    end = 16.dp,
                                    bottom = if (index == displayedApps.lastIndex) 0.dp else 2.dp,
                                ),
                            ),
                        ) {
                            SettingsPreferenceItem(
                                title = title,
                                summary = summary,
                                position = cardPositionFor(index, displayedApps.size),
                                enabled = accessControlEnabled,
                                icon = {
                                    DrawableImage(
                                        drawable = app.icon,
                                        contentDescription = null,
                                        size = 36.dp,
                                    )
                                },
                                onClick = if (accessControlEnabled) {
                                    { onClickApp(app) }
                                } else {
                                    null
                                },
                                trailing = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.alpha(if (accessControlEnabled) 1f else 0.38f),
                                    ) {
                                        if (app.attemptCount > 0) {
                                            Surface(
                                                shape = CircleShape,
                                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                            ) {
                                                Text(
                                                    text = stringResource(
                                                        R.string.app_list_attempt_badge,
                                                        app.attemptCount,
                                                    ),
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontWeight = FontWeight.SemiBold,
                                                    ),
                                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                                    modifier = Modifier.padding(
                                                        horizontal = 8.dp,
                                                        vertical = 3.dp,
                                                    ),
                                                )
                                            }
                                        }
                                        SettingsChevronIcon()
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }

        if (selectedApp != null && accessControlEnabled) {
            AppPolicyPickerDialog(
                app = selectedApp,
                onDismiss = onDismissDialog,
                onSelectMode = { mode -> onSelectPolicy(selectedApp, mode) },
            )
        }
    }

    @Composable
    private fun AppPolicyPickerDialog(
        app: ManagedAppRow,
        onDismiss: () -> Unit,
        onSelectMode: (Int) -> Unit,
    ) {
        val view = LocalView.current
        val options = listOf(
            Triple(
                AppListAccessManager.MODE_FILTERED,
                stringResource(R.string.app_list_mode_filtered),
                stringResource(R.string.app_list_mode_filtered_desc),
            ),
            Triple(
                AppListAccessManager.MODE_ALLOW_ALL,
                stringResource(R.string.app_list_mode_allow_all),
                stringResource(R.string.app_list_mode_allow_all_desc),
            ),
            Triple(
                AppListAccessManager.MODE_DENY,
                stringResource(R.string.app_list_mode_deny),
                stringResource(R.string.app_list_mode_deny_desc),
            ),
        )
        val headerTitle = if (!app.spaceLabel.isNullOrBlank()) {
            "${app.label} · ${app.spaceLabel}"
        } else {
            app.label
        }

        AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                HideNonSystemOverlaysInDialog()
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = headerTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = app.packageName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (app.attemptCount > 0 && app.lastAttemptApi.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.app_list_dialog_last_attempt,
                                    app.lastAttemptApi,
                                    app.attemptCount,
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                    options.forEach { (mode, label, desc) ->
                        val isSelected = app.mode == mode
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .clickable {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    onSelectMode(mode)
                                },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = null,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.titleSmall.copy(
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = desc,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.app_list_cancel))
                }
            },
        )
    }
}
