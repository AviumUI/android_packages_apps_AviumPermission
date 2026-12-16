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
package org.avium.permission.ui.clipboard

import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.avium.app.ClipboardAccessManager
import org.avium.permission.R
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
import org.avium.permission.ui.compose.animateSettingsItem
import org.avium.permission.ui.compose.cardPositionFor
import org.avium.provider.SettingsExt
import org.json.JSONException
import org.json.JSONObject
import java.text.Collator
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

class ClipboardManagementActivity : ComponentActivity() {

    private data class RuleSnapshot(
        val readMode: Int = ClipboardAccessManager.MODE_ASK,
        val readExpiryMs: Long = 0L,
        val writeMode: Int = ClipboardAccessManager.MODE_ASK,
        val writeExpiryMs: Long = 0L,
    )

    private data class ManagedAppRow(
        val userId: Int,
        val spaceLabel: String?,
        val isClone: Boolean,
        val isPrivate: Boolean,
        val isWork: Boolean,
        val packageName: String,
        val label: String,
        val icon: Drawable,
        val isSystemApp: Boolean,
        val readMode: Int,
        val readExpiryMs: Long,
        val writeMode: Int,
        val writeExpiryMs: Long,
    ) {
        val key: String get() = ClipboardProfileHelper.appKey(userId, packageName)
    }

    private data class SystemAppCandidate(
        val userId: Int,
        val spaceLabel: String?,
        val packageName: String,
        val label: String,
        val icon: Drawable,
        val managed: Boolean,
    ) {
        val key: String get() = ClipboardProfileHelper.appKey(userId, packageName)
    }

    private data class LoadedState(
        val managedApps: List<ManagedAppRow>,
        val systemCandidates: List<SystemAppCandidate>,
        val managedSystemCount: Int,
        val hasWorkApps: Boolean,
        val hasCloneApps: Boolean,
        val hasPrivateApps: Boolean,
        val tempDurationMinutes: Int,
        val loggingEnabled: Boolean,
    )

    private enum class AppFilter {
        ALL,
        ALLOWED,
        ASK,
        DENIED,
        SYSTEM,
        WORK,
        CLONE,
        PRIVATE,
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var generation = 0
    private var resumed = false
    private var receiverRegistered = false
    private var profileReceiverRegistered = false
    private val observedResolvers = ArrayList<ContentResolver>()

    private var query by mutableStateOf("")
    private var appFilter by mutableStateOf(AppFilter.ALL)
    private var loading by mutableStateOf(false)
    private var loadedState by mutableStateOf<LoadedState?>(null)
    private var showDurationDialog by mutableStateOf(false)
    private var showSystemAppsDialog by mutableStateOf(false)

    private val settingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (resumed) refresh()
        }
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (resumed) refresh()
        }
    }

    private val profileReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Clear cached state immediately so locked private-space apps are never retained.
            loadedState = null
            if (resumed) {
                reregisterObservers()
                refresh()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        title = getString(R.string.clipboard_title)
        window.addSystemFlags(WindowManager.LayoutParams.SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS)
        query = savedInstanceState?.getString("query").orEmpty()
        appFilter = savedInstanceState?.getString("appFilter")
            ?.let { name -> AppFilter.entries.firstOrNull { it.name == name } }
            ?: AppFilter.ALL

        val deepLinkPkg = extractTargetPackage(intent)
        if (!deepLinkPkg.isNullOrBlank()) {
            val deepLinkUser = intent.getIntExtra(
                ClipboardAccessManager.EXTRA_USER_ID,
                UserHandle.myUserId(),
            )
            if (ClipboardProfileHelper.isAccessibleUser(this, deepLinkUser)) {
                openAppClipboardPermission(deepLinkPkg, deepLinkUser)
            }
            finish()
            return
        }

        setContent {
            AviumPermissionTheme {
                ClipboardManagementScreen(
                    query = query,
                    filter = appFilter,
                    loading = loading,
                    state = loadedState,
                    showDurationDialog = showDurationDialog,
                    showSystemAppsDialog = showSystemAppsDialog,
                    onBack = { finish() },
                    onQueryChange = { query = it },
                    onFilterChange = { appFilter = it },
                    onClearFilters = {
                        query = ""
                        appFilter = AppFilter.ALL
                    },
                    onOpenLogs = { startActivity(Intent(this, ClipboardLogActivity::class.java)) },
                    onOpenDurationDialog = { showDurationDialog = true },
                    onDismissDurationDialog = { showDurationDialog = false },
                    onSaveDuration = { minutes ->
                        showDurationDialog = false
                        saveTempDuration(minutes)
                    },
                    onOpenSystemAppsDialog = { showSystemAppsDialog = true },
                    onDismissSystemAppsDialog = { showSystemAppsDialog = false },
                    onSaveSystemApps = { selected ->
                        showSystemAppsDialog = false
                        saveManagedSystemApps(selected)
                    },
                    onClickApp = { app -> openAppClipboardPermission(app.packageName, app.userId) },
                    onRetry = { refresh() },
                )
            }
        }
    }

    private fun extractTargetPackage(intent: Intent?): String? {
        if (intent == null) return null
        return intent.getStringExtra(ClipboardAccessManager.EXTRA_PACKAGE_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: intent.getStringExtra(Intent.EXTRA_PACKAGE_NAME)?.takeIf { it.isNotBlank() }
    }

    private fun openAppClipboardPermission(packageName: String, userId: Int) {
        startActivity(
            Intent(this, AppClipboardPermissionActivity::class.java).apply {
                putExtra(ClipboardAccessManager.EXTRA_PACKAGE_NAME, packageName)
                putExtra(ClipboardAccessManager.EXTRA_USER_ID, userId)
            },
        )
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
        reregisterObservers()
        refresh()
    }

    override fun onPause() {
        resumed = false
        generation++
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
        unregisterObservers()
        super.onPause()
    }

    private fun reregisterObservers() {
        unregisterObservers()
        val keys = listOf(
            SettingsExt.Secure.AVIUM_CLIPBOARD_RULES,
            SettingsExt.Secure.AVIUM_CLIPBOARD_MANAGED_SYSTEM_APPS,
            SettingsExt.Secure.AVIUM_CLIPBOARD_TEMP_DURATION_MINUTES,
            SettingsExt.Secure.AVIUM_CLIPBOARD_LOGGING_ENABLED,
        )
        for (profile in ClipboardProfileHelper.activeProfiles(this)) {
            val resolver = try {
                if (profile.userId == UserHandle.myUserId()) {
                    contentResolver
                } else {
                    createContextAsUser(profile.userHandle, 0).contentResolver
                }
            } catch (_: RuntimeException) {
                continue
            }
            keys.forEach { key ->
                resolver.registerContentObserver(
                    Settings.Secure.getUriFor(key),
                    false,
                    settingsObserver,
                )
            }
            observedResolvers.add(resolver)
        }
    }

    private fun unregisterObservers() {
        for (resolver in observedResolvers) {
            try {
                resolver.unregisterContentObserver(settingsObserver)
            } catch (_: RuntimeException) {
            }
        }
        observedResolvers.clear()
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
                loading = false
            }
        }
    }

    private fun loadState(context: Context): LoadedState {
        val ownerId = ClipboardProfileHelper.ownerUserId(context)
        val profiles = ClipboardProfileHelper.activeProfiles(context)
        val manager = context.getSystemService(ClipboardAccessManager::class.java)
        val tempDuration = manager?.getTemporaryDurationMinutes(ownerId)
            ?: ClipboardAccessManager.DEFAULT_TEMP_DURATION_MINUTES
        val loggingEnabled = manager?.isLoggingEnabled(ownerId) ?: true

        val collator = Collator.getInstance()
        val hostPm = context.packageManager
        val managedRows = ArrayList<ManagedAppRow>()
        val systemCandidates = ArrayList<SystemAppCandidate>()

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
            val rulesMap = parseRulesJson(manager?.getAllRulesJson(userId) ?: "{}")
            val managedSystemSet = manager?.getManagedSystemApps(userId)?.toSet() ?: emptySet()
            val installed = try {
                pm.getInstalledApplications(0)
            } catch (_: RuntimeException) {
                emptyList()
            }

            for (app in installed) {
                if (!app.enabled) continue
                val isSys = (app.flags and
                    (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
                val exempt = manager?.isCoreExemptPackage(app.packageName, userId) == true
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

                if (isSys) {
                    val isManaged = app.packageName in managedSystemSet
                    systemCandidates.add(
                        SystemAppCandidate(
                            userId = userId,
                            spaceLabel = profile.spaceLabel,
                            packageName = app.packageName,
                            label = label,
                            icon = icon,
                            managed = isManaged,
                        ),
                    )
                    if (isManaged) {
                        val rule = rulesMap[app.packageName] ?: RuleSnapshot()
                        managedRows.add(
                            ManagedAppRow(
                                userId = userId,
                                spaceLabel = profile.spaceLabel,
                                isClone = profile.isClone,
                                isPrivate = profile.isPrivate,
                                isWork = profile.isWork,
                                packageName = app.packageName,
                                label = label,
                                icon = icon,
                                isSystemApp = true,
                                readMode = rule.readMode,
                                readExpiryMs = rule.readExpiryMs,
                                writeMode = rule.writeMode,
                                writeExpiryMs = rule.writeExpiryMs,
                            ),
                        )
                    }
                } else {
                    val rule = rulesMap[app.packageName] ?: RuleSnapshot()
                    managedRows.add(
                        ManagedAppRow(
                            userId = userId,
                            spaceLabel = profile.spaceLabel,
                            isClone = profile.isClone,
                            isPrivate = profile.isPrivate,
                            isWork = profile.isWork,
                            packageName = app.packageName,
                            label = label,
                            icon = icon,
                            isSystemApp = false,
                            readMode = rule.readMode,
                            readExpiryMs = rule.readExpiryMs,
                            writeMode = rule.writeMode,
                            writeExpiryMs = rule.writeExpiryMs,
                        ),
                    )
                }
            }
        }

        managedRows.sortWith { a, b ->
            val cmp = collator.compare(a.label, b.label)
            if (cmp != 0) cmp else a.userId.compareTo(b.userId)
        }
        systemCandidates.sortWith { a, b ->
            val cmp = collator.compare(a.label, b.label)
            if (cmp != 0) cmp else a.userId.compareTo(b.userId)
        }

        return LoadedState(
            managedApps = managedRows,
            systemCandidates = systemCandidates,
            managedSystemCount = managedRows.count { it.isSystemApp },
            hasWorkApps = managedRows.any { it.isWork },
            hasCloneApps = managedRows.any { it.isClone },
            hasPrivateApps = managedRows.any { it.isPrivate },
            tempDurationMinutes = tempDuration,
            loggingEnabled = loggingEnabled,
        )
    }

    private fun parseRulesJson(raw: String): Map<String, RuleSnapshot> {
        val result = HashMap<String, RuleSnapshot>()
        try {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val pkg = keys.next()
                val obj = root.optJSONObject(pkg) ?: continue
                result[pkg] = RuleSnapshot(
                    readMode = obj.optInt("r", ClipboardAccessManager.MODE_ASK),
                    readExpiryMs = obj.optLong("rExp", 0L),
                    writeMode = obj.optInt("w", ClipboardAccessManager.MODE_ASK),
                    writeExpiryMs = obj.optLong("wExp", 0L),
                )
            }
        } catch (_: JSONException) {
        }
        return result
    }

    private fun saveTempDuration(minutes: Int) {
        val appContext = applicationContext
        val profiles = ClipboardProfileHelper.activeProfiles(appContext)
        runOnWorker {
            var allOk = true
            try {
                val manager = appContext.getSystemService(ClipboardAccessManager::class.java)
                if (manager == null) {
                    allOk = false
                } else {
                    for (profile in profiles) {
                        if (!manager.setTemporaryDurationMinutes(minutes, profile.userId)) {
                            allOk = false
                        }
                    }
                }
            } catch (_: RuntimeException) {
                allOk = false
            }
            mainHandler.post {
                if (!allOk) {
                    Toast.makeText(appContext, R.string.clipboard_save_failed, Toast.LENGTH_SHORT)
                        .show()
                }
                if (resumed) refresh()
            }
        }
    }

    private fun saveManagedSystemApps(selectedKeys: Set<String>) {
        val currentState = loadedState ?: return
        val appContext = applicationContext
        val candidatesByKey = currentState.systemCandidates.associateBy { it.key }
        val existingManaged = currentState.systemCandidates
            .filter { it.managed }
            .map { it.key }
            .toSet()
        val toAdd = selectedKeys - existingManaged
        val toRemove = existingManaged - selectedKeys
        if (toAdd.isEmpty() && toRemove.isEmpty()) return

        runOnWorker {
            var allOk = true
            try {
                val manager = appContext.getSystemService(ClipboardAccessManager::class.java)
                if (manager == null) {
                    allOk = false
                } else {
                    for (key in toAdd) {
                        val candidate = candidatesByKey[key] ?: continue
                        if (!manager.setSystemAppManaged(candidate.packageName, true, candidate.userId)) {
                            allOk = false
                        }
                    }
                    for (key in toRemove) {
                        val candidate = candidatesByKey[key] ?: continue
                        if (!manager.setSystemAppManaged(candidate.packageName, false, candidate.userId)) {
                            allOk = false
                        }
                    }
                }
            } catch (_: RuntimeException) {
                allOk = false
            }
            mainHandler.post {
                if (!allOk) {
                    Toast.makeText(appContext, R.string.clipboard_save_failed, Toast.LENGTH_SHORT)
                        .show()
                }
                if (resumed) refresh()
            }
        }
    }

    @Composable
    private fun policyLabel(mode: Int, expiryMs: Long): String {
        val now = System.currentTimeMillis()
        return when (mode) {
            ClipboardAccessManager.MODE_ALLOW_ALWAYS ->
                stringResource(R.string.clipboard_policy_allow_always)
            ClipboardAccessManager.MODE_ALLOW_FOREGROUND ->
                stringResource(R.string.clipboard_policy_allow_foreground)
            ClipboardAccessManager.MODE_ALLOW_TEMPORARY -> {
                if (expiryMs > now) {
                    val remainingMin = ((expiryMs - now + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
                    stringResource(R.string.clipboard_policy_allow_temporary_remaining, remainingMin)
                } else {
                    stringResource(R.string.clipboard_policy_ask)
                }
            }
            ClipboardAccessManager.MODE_DENY_ALWAYS ->
                stringResource(R.string.clipboard_policy_deny_always)
            else -> stringResource(R.string.clipboard_policy_ask)
        }
    }

    private fun effectiveMode(mode: Int, expiryMs: Long, nowMs: Long): Int =
        if (mode == ClipboardAccessManager.MODE_ALLOW_TEMPORARY && expiryMs <= nowMs) {
            ClipboardAccessManager.MODE_ASK
        } else {
            mode
        }

    private fun isAllowedMode(mode: Int): Boolean =
        mode == ClipboardAccessManager.MODE_ALLOW_ALWAYS ||
            mode == ClipboardAccessManager.MODE_ALLOW_FOREGROUND ||
            mode == ClipboardAccessManager.MODE_ALLOW_TEMPORARY

    private fun matchesFilter(row: ManagedAppRow, filter: AppFilter, nowMs: Long): Boolean {
        val rMode = effectiveMode(row.readMode, row.readExpiryMs, nowMs)
        val wMode = effectiveMode(row.writeMode, row.writeExpiryMs, nowMs)
        return when (filter) {
            AppFilter.ALL -> true
            AppFilter.ALLOWED -> isAllowedMode(rMode) || isAllowedMode(wMode)
            AppFilter.ASK -> rMode == ClipboardAccessManager.MODE_ASK || wMode == ClipboardAccessManager.MODE_ASK
            AppFilter.DENIED -> rMode == ClipboardAccessManager.MODE_DENY_ALWAYS ||
                wMode == ClipboardAccessManager.MODE_DENY_ALWAYS
            AppFilter.SYSTEM -> row.isSystemApp
            AppFilter.WORK -> row.isWork
            AppFilter.CLONE -> row.isClone
            AppFilter.PRIVATE -> row.isPrivate
        }
    }

    @Composable
    private fun ClipboardManagementScreen(
        query: String,
        filter: AppFilter,
        loading: Boolean,
        state: LoadedState?,
        showDurationDialog: Boolean,
        showSystemAppsDialog: Boolean,
        onBack: () -> Unit,
        onQueryChange: (String) -> Unit,
        onFilterChange: (AppFilter) -> Unit,
        onClearFilters: () -> Unit,
        onOpenLogs: () -> Unit,
        onOpenDurationDialog: () -> Unit,
        onDismissDurationDialog: () -> Unit,
        onSaveDuration: (Int) -> Unit,
        onOpenSystemAppsDialog: () -> Unit,
        onDismissSystemAppsDialog: () -> Unit,
        onSaveSystemApps: (Set<String>) -> Unit,
        onClickApp: (ManagedAppRow) -> Unit,
        onRetry: () -> Unit,
    ) {
        val view = LocalView.current
        val trimmedQuery = query.trim()
        val nowMs = System.currentTimeMillis()
        val filterCounts = remember(state) {
            val all = state?.managedApps.orEmpty()
            val now = System.currentTimeMillis()
            mapOf(
                AppFilter.ALL to all.size,
                AppFilter.ALLOWED to all.count { matchesFilter(it, AppFilter.ALLOWED, now) },
                AppFilter.ASK to all.count { matchesFilter(it, AppFilter.ASK, now) },
                AppFilter.DENIED to all.count { matchesFilter(it, AppFilter.DENIED, now) },
                AppFilter.SYSTEM to all.count { it.isSystemApp },
                AppFilter.WORK to all.count { it.isWork },
                AppFilter.CLONE to all.count { it.isClone },
                AppFilter.PRIVATE to all.count { it.isPrivate },
            )
        }
        val activeFilter = when {
            filter == AppFilter.SYSTEM && (state?.managedSystemCount ?: 0) == 0 -> AppFilter.ALL
            filter == AppFilter.WORK && state?.hasWorkApps != true -> AppFilter.ALL
            filter == AppFilter.CLONE && state?.hasCloneApps != true -> AppFilter.ALL
            filter == AppFilter.PRIVATE && state?.hasPrivateApps != true -> AppFilter.ALL
            else -> filter
        }
        val visibleApps = remember(state, trimmedQuery, activeFilter) {
            val all = state?.managedApps.orEmpty()
            all.filter { app ->
                val matchesQuery = trimmedQuery.isEmpty() ||
                    app.label.contains(trimmedQuery, ignoreCase = true) ||
                    app.packageName.contains(trimmedQuery, ignoreCase = true) ||
                    (app.spaceLabel?.contains(trimmedQuery, ignoreCase = true) == true)
                matchesQuery && matchesFilter(app, activeFilter, nowMs)
            }
        }
        val hasActiveFilter = trimmedQuery.isNotEmpty() || activeFilter != AppFilter.ALL

        PermissionSettingsScaffold(
            title = stringResource(R.string.clipboard_title),
            onBack = onBack,
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp),
            ) {
                item(key = "general_header") {
                    SettingsSectionHeader(title = stringResource(R.string.clipboard_general_section))
                }
                item(key = "general_cards") {
                    val tempMin = state?.tempDurationMinutes
                        ?: ClipboardAccessManager.DEFAULT_TEMP_DURATION_MINUTES
                    val logEnabled = state?.loggingEnabled ?: true
                    val sysCount = state?.managedSystemCount ?: 0
                    SettingsCardGroup {
                        SettingsPreferenceItem(
                            title = stringResource(R.string.clipboard_log_title),
                            summary = stringResource(
                                if (logEnabled) {
                                    R.string.clipboard_log_entry_enabled_summary
                                } else {
                                    R.string.clipboard_log_entry_disabled_summary
                                },
                            ),
                            position = SettingsCardPosition.First,
                            onClick = onOpenLogs,
                            trailing = { SettingsChevronIcon() },
                        )
                        SettingsPreferenceItem(
                            title = stringResource(R.string.clipboard_temp_duration_title),
                            summary = stringResource(R.string.clipboard_temp_duration_summary, tempMin),
                            position = SettingsCardPosition.Middle,
                            onClick = onOpenDurationDialog,
                            trailing = { SettingsChevronIcon() },
                        )
                        SettingsPreferenceItem(
                            title = stringResource(R.string.clipboard_manage_system_apps_title),
                            summary = if (sysCount == 0) {
                                stringResource(R.string.clipboard_manage_system_apps_summary_none)
                            } else {
                                stringResource(
                                    R.string.clipboard_manage_system_apps_summary_count,
                                    sysCount,
                                )
                            },
                            position = SettingsCardPosition.Last,
                            onClick = onOpenSystemAppsDialog,
                            trailing = { SettingsChevronIcon() },
                        )
                    }
                }

                item(key = "search_bar") {
                    SettingsSearchBar(
                        query = query,
                        onQueryChange = onQueryChange,
                        placeholder = stringResource(R.string.clipboard_filter_hint),
                        modifier = Modifier.padding(
                            start = 16.dp,
                            end = 16.dp,
                            top = 14.dp,
                            bottom = 6.dp,
                        ),
                    )
                }

                if (state != null && state.managedApps.isNotEmpty()) {
                    item(key = "filter_chips") {
                        val chipOptions = buildList {
                            add(AppFilter.ALL to stringResource(R.string.clipboard_filter_all))
                            add(AppFilter.ALLOWED to stringResource(R.string.clipboard_filter_allowed))
                            add(AppFilter.ASK to stringResource(R.string.clipboard_filter_ask))
                            add(AppFilter.DENIED to stringResource(R.string.clipboard_filter_denied))
                            if (state.managedSystemCount > 0) {
                                add(AppFilter.SYSTEM to stringResource(R.string.clipboard_filter_system))
                            }
                            if (state.hasWorkApps) {
                                add(AppFilter.WORK to stringResource(R.string.profile_work))
                            }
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
                                        Text(
                                            text = if (count > 0 || chipFilter == AppFilter.ALL) {
                                                "$label ($count)"
                                            } else {
                                                label
                                            },
                                        )
                                    },
                                )
                            }
                        }
                    }
                }

                item(key = "apps_header") {
                    SettingsSectionHeader(
                        title = if (state != null) {
                            stringResource(R.string.clipboard_apps_section_count, visibleApps.size)
                        } else {
                            stringResource(R.string.clipboard_apps_section)
                        },
                    )
                }

                if (loading && state == null) {
                    item(key = "loading") {
                        SettingsCardGroup {
                            SettingsPreferenceItem(
                                title = stringResource(R.string.clipboard_loading),
                                position = SettingsCardPosition.Single,
                                trailing = { SettingsLoadingIndicator() },
                            )
                        }
                    }
                } else if (state == null) {
                    item(key = "load_failed") {
                        SettingsCardGroup {
                            SettingsPreferenceItem(
                                title = stringResource(R.string.clipboard_load_failed),
                                position = SettingsCardPosition.Single,
                                onClick = onRetry,
                            )
                        }
                    }
                } else if (visibleApps.isEmpty()) {
                    item(key = "empty") {
                        SettingsCardGroup {
                            SettingsPreferenceItem(
                                title = stringResource(R.string.clipboard_empty),
                                position = SettingsCardPosition.Single,
                                trailing = if (hasActiveFilter) {
                                    {
                                        TextButton(onClick = onClearFilters) {
                                            Text(stringResource(R.string.clipboard_filter_clear))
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
                        items = visibleApps,
                        key = { _, app -> app.key },
                    ) { index, app ->
                        val readText = policyLabel(app.readMode, app.readExpiryMs)
                        val writeText = policyLabel(app.writeMode, app.writeExpiryMs)
                        val badges = buildList {
                            if (!app.spaceLabel.isNullOrBlank()) add(app.spaceLabel)
                            if (app.isSystemApp) add(stringResource(R.string.clipboard_system_app_badge))
                        }
                        val title = if (badges.isNotEmpty()) {
                            "${app.label} · ${badges.joinToString(" · ")}"
                        } else {
                            app.label
                        }
                        Box(
                            modifier = animateSettingsItem(
                                Modifier.padding(
                                    start = 16.dp,
                                    end = 16.dp,
                                    bottom = if (index == visibleApps.lastIndex) 0.dp else 2.dp,
                                ),
                            ),
                        ) {
                            SettingsPreferenceItem(
                                title = title,
                                summary = stringResource(
                                    R.string.clipboard_app_summary_format,
                                    readText,
                                    writeText,
                                ),
                                position = cardPositionFor(index, visibleApps.size),
                                icon = {
                                    DrawableImage(
                                        drawable = app.icon,
                                        contentDescription = null,
                                        size = 36.dp,
                                    )
                                },
                                onClick = { onClickApp(app) },
                                trailing = { SettingsChevronIcon() },
                            )
                        }
                    }
                }
            }
        }

        if (showDurationDialog) {
            TempDurationDialog(
                initialMinutes = state?.tempDurationMinutes
                    ?: ClipboardAccessManager.DEFAULT_TEMP_DURATION_MINUTES,
                onDismiss = onDismissDurationDialog,
                onSave = onSaveDuration,
            )
        }

        if (showSystemAppsDialog && state != null) {
            SystemAppsPickerDialog(
                candidates = state.systemCandidates,
                onDismiss = onDismissSystemAppsDialog,
                onSave = onSaveSystemApps,
            )
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun TempDurationDialog(
        initialMinutes: Int,
        onDismiss: () -> Unit,
        onSave: (Int) -> Unit,
    ) {
        val view = LocalView.current
        var text by remember(initialMinutes) { mutableStateOf(initialMinutes.toString()) }
        var error by remember { mutableStateOf(false) }
        val presets = listOf(5, 15, 30, 60, 120)

        AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                HideNonSystemOverlaysInDialog()
                Text(stringResource(R.string.clipboard_temp_duration_dialog_title))
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        presets.forEach { preset ->
                            val selected = text.toIntOrNull() == preset
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    text = preset.toString()
                                    error = false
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
                                    Text(stringResource(R.string.clipboard_temp_preset_minutes, preset))
                                },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = text,
                        onValueChange = { value ->
                            text = value.filter { it.isDigit() }.take(4)
                            error = false
                        },
                        singleLine = true,
                        isError = error,
                        label = { Text(stringResource(R.string.clipboard_temp_duration_dialog_hint)) },
                        supportingText = if (error) {
                            { Text(stringResource(R.string.clipboard_temp_duration_invalid)) }
                        } else {
                            null
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val parsed = text.toIntOrNull()
                        if (parsed == null ||
                            parsed < ClipboardAccessManager.MIN_TEMP_DURATION_MINUTES ||
                            parsed > ClipboardAccessManager.MAX_TEMP_DURATION_MINUTES
                        ) {
                            error = true
                        } else {
                            onSave(parsed)
                        }
                    },
                ) {
                    Text(stringResource(R.string.clipboard_save))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.clipboard_cancel))
                }
            },
        )
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun SystemAppsPickerDialog(
        candidates: List<SystemAppCandidate>,
        onDismiss: () -> Unit,
        onSave: (Set<String>) -> Unit,
    ) {
        val view = LocalView.current
        val fastEffects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        val fastSpatial = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
        var search by remember { mutableStateOf("") }
        var selected by remember(candidates) {
            mutableStateOf(candidates.filter { it.managed }.map { it.key }.toSet())
        }
        val orderedCandidates = remember(candidates) {
            candidates.sortedByDescending { it.managed }
        }
        val filtered = remember(orderedCandidates, search) {
            val q = search.trim()
            if (q.isEmpty()) {
                orderedCandidates
            } else {
                orderedCandidates.filter {
                    it.label.contains(q, ignoreCase = true) ||
                        it.packageName.contains(q, ignoreCase = true) ||
                        (it.spaceLabel?.contains(q, ignoreCase = true) == true)
                }
            }
        }

        AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                HideNonSystemOverlaysInDialog()
                Text(stringResource(R.string.clipboard_manage_system_apps_dialog_title))
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        singleLine = true,
                        placeholder = { Text(stringResource(R.string.clipboard_filter_hint)) },
                        leadingIcon = {
                            Icon(imageVector = Icons.Filled.Search, contentDescription = null)
                        },
                        trailingIcon = {
                            AnimatedVisibility(
                                visible = search.isNotEmpty(),
                                enter = fadeIn(fastEffects) + scaleIn(initialScale = 0.7f, animationSpec = fastSpatial),
                                exit = fadeOut(fastEffects) + scaleOut(targetScale = 0.7f, animationSpec = fastSpatial),
                            ) {
                                IconButton(onClick = { search = "" }) {
                                    Icon(imageVector = Icons.Filled.Close, contentDescription = null)
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    if (filtered.isEmpty()) {
                        Text(
                            text = stringResource(R.string.clipboard_manage_system_apps_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 16.dp),
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 360.dp),
                        ) {
                            items(items = filtered, key = { it.key }) { item ->
                                val isChecked = item.key in selected
                                val itemTitle = if (!item.spaceLabel.isNullOrBlank()) {
                                    "${item.label} · ${item.spaceLabel}"
                                } else {
                                    item.label
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                            selected = if (isChecked) {
                                                selected - item.key
                                            } else {
                                                selected + item.key
                                            }
                                        }
                                        .padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    DrawableImage(
                                        drawable = item.icon,
                                        contentDescription = null,
                                        size = 32.dp,
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = itemTitle,
                                            style = MaterialTheme.typography.bodyLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = item.packageName,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Checkbox(
                                        checked = isChecked,
                                        onCheckedChange = null,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onSave(selected) }) {
                    Text(
                        if (selected.isNotEmpty()) {
                            stringResource(R.string.clipboard_save_count, selected.size)
                        } else {
                            stringResource(R.string.clipboard_save)
                        },
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.clipboard_cancel))
                }
            },
        )
    }
}
