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
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
import org.avium.permission.ui.compose.animateSettingsItem
import org.avium.permission.ui.compose.cardPositionFor
import org.avium.provider.SettingsExt
import org.json.JSONArray
import org.json.JSONException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

class ClipboardLogActivity : ComponentActivity() {

    private enum class LogFilter {
        ALL,
        READ,
        WRITE,
        DENIED,
    }

    private data class LogEntryItem(
        val id: String,
        val userId: Int,
        val spaceLabel: String?,
        val timestampMs: Long,
        val packageName: String,
        val appLabel: String,
        val appIcon: Drawable?,
        val op: Int,
        val allowed: Boolean,
        val isSystemApp: Boolean,
        val manageable: Boolean,
    ) {
        val appKey: String get() = ClipboardProfileHelper.appKey(userId, packageName)
    }

    private data class LoadedLogs(
        val entries: List<LogEntryItem>,
        val managedSystemApps: Set<String>,
        val loggingEnabled: Boolean,
        val filterAppLabel: String?,
        val filterAppManageable: Boolean,
        val filterUserAccessible: Boolean = true,
    )

    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var generation = 0
    private var resumed = false
    private var profileReceiverRegistered = false
    private val observedResolvers = ArrayList<ContentResolver>()

    private var loading by mutableStateOf(false)
    private var loadedLogs by mutableStateOf<LoadedLogs?>(null)
    private var logFilter by mutableStateOf(LogFilter.ALL)
    private var filterPackage by mutableStateOf<String?>(null)
    private var filterUserId by mutableStateOf(UserHandle.myUserId())
    private var showAllSystemApps by mutableStateOf(false)
    private var menuExpanded by mutableStateOf(false)
    private var showAboutDialog by mutableStateOf(false)
    private var showClearConfirmDialog by mutableStateOf(false)

    private val settingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (resumed) refresh()
        }
    }

    private val profileReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            loadedLogs = null
            if (filterPackage != null &&
                !ClipboardProfileHelper.isAccessibleUser(this@ClipboardLogActivity, filterUserId)
            ) {
                filterPackage = null
                filterUserId = UserHandle.myUserId()
                logFilter = LogFilter.ALL
            }
            if (resumed) {
                reregisterObservers()
                refresh()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        title = getString(R.string.clipboard_log_title)
        window.addSystemFlags(WindowManager.LayoutParams.SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS)
        showAllSystemApps = savedInstanceState?.getBoolean("showAllSystemApps", false) ?: false
        logFilter = savedInstanceState?.getString("logFilter")
            ?.let { name -> LogFilter.entries.firstOrNull { it.name == name } }
            ?: LogFilter.ALL
        if (savedInstanceState != null) {
            val savedPkg = savedInstanceState.getString("filterPackage")?.takeIf { it.isNotBlank() }
            val savedUid = savedInstanceState.getInt("filterUserId", UserHandle.myUserId())
            if (savedPkg != null && ClipboardProfileHelper.isAccessibleUser(this, savedUid)) {
                filterPackage = savedPkg
                filterUserId = savedUid
            } else {
                filterPackage = null
                filterUserId = UserHandle.myUserId()
            }
        } else {
            parseFilterFromIntent(intent)
        }

        setContent {
            AviumPermissionTheme {
                ClipboardLogScreen(
                    loading = loading,
                    loaded = loadedLogs,
                    filter = logFilter,
                    filterPackage = filterPackage,
                    filterUserId = filterUserId,
                    showAllSystemApps = showAllSystemApps,
                    menuExpanded = menuExpanded,
                    showAboutDialog = showAboutDialog,
                    showClearConfirmDialog = showClearConfirmDialog,
                    onBack = { finish() },
                    onFilterChange = { logFilter = it },
                    onClearFilter = { logFilter = LogFilter.ALL },
                    onClearAppFilter = {
                        filterPackage = null
                        logFilter = LogFilter.ALL
                    },
                    onOpenAppPermission = { pkg, userId -> openAppClipboardPermission(pkg, userId) },
                    onToggleMenu = { menuExpanded = it },
                    onToggleLogging = { enabled ->
                        menuExpanded = false
                        setLoggingEnabled(enabled)
                    },
                    onToggleShowAllSystemApps = {
                        menuExpanded = false
                        showAllSystemApps = !showAllSystemApps
                    },
                    onOpenAbout = {
                        menuExpanded = false
                        showAboutDialog = true
                    },
                    onDismissAbout = { showAboutDialog = false },
                    onOpenClearConfirm = {
                        menuExpanded = false
                        showClearConfirmDialog = true
                    },
                    onDismissClearConfirm = { showClearConfirmDialog = false },
                    onConfirmClear = {
                        showClearConfirmDialog = false
                        clearLogs()
                    },
                )
            }
        }
    }

    private fun openAppClipboardPermission(packageName: String, userId: Int) {
        startActivity(
            Intent(this, AppClipboardPermissionActivity::class.java).apply {
                putExtra(ClipboardAccessManager.EXTRA_PACKAGE_NAME, packageName)
                putExtra(ClipboardAccessManager.EXTRA_USER_ID, userId)
            },
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val prevPkg = filterPackage
        val prevUid = filterUserId
        parseFilterFromIntent(intent)
        if (filterPackage != prevPkg || filterUserId != prevUid) {
            logFilter = LogFilter.ALL
            if (resumed) refresh()
        }
    }

    private fun parseFilterFromIntent(intent: Intent?) {
        if (intent == null) return
        val pkg = intent.getStringExtra(EXTRA_FILTER_PACKAGE)?.takeIf { it.isNotBlank() }
            ?: intent.getStringExtra(ClipboardAccessManager.EXTRA_PACKAGE_NAME)
                ?.takeIf { it.isNotBlank() }
            ?: return
        val fallbackUid = intent.getIntExtra(
            ClipboardAccessManager.EXTRA_USER_ID,
            UserHandle.myUserId(),
        )
        val uid = intent.getIntExtra(EXTRA_FILTER_USER_ID, fallbackUid)
        if (!ClipboardProfileHelper.isAccessibleUser(this, uid)) {
            filterPackage = null
            filterUserId = UserHandle.myUserId()
            return
        }
        filterPackage = pkg
        filterUserId = uid
        ClipboardLiveNotificationReceiver.cancelAlertNotification(this, pkg, uid)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("showAllSystemApps", showAllSystemApps)
        outState.putString("logFilter", logFilter.name)
        outState.putString("filterPackage", filterPackage)
        outState.putInt("filterUserId", filterUserId)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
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
        if (filterPackage != null && !ClipboardProfileHelper.isAccessibleUser(this, filterUserId)) {
            filterPackage = null
            filterUserId = UserHandle.myUserId()
            logFilter = LogFilter.ALL
        }
        reregisterObservers()
        refresh()
    }

    override fun onPause() {
        resumed = false
        generation++
        loadedLogs = null
        menuExpanded = false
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
            SettingsExt.Secure.AVIUM_CLIPBOARD_LOGGING_ENABLED,
            SettingsExt.Secure.AVIUM_CLIPBOARD_MANAGED_SYSTEM_APPS,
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
        val targetFilterPkg = filterPackage
        val targetFilterUserId = filterUserId
        loading = true
        runOnWorker {
            val next = try {
                loadLogs(appContext, targetFilterPkg, targetFilterUserId)
            } catch (_: RuntimeException) {
                null
            }
            mainHandler.post {
                if (!resumed || revision != generation) return@post
                if (next != null && !next.filterUserAccessible) {
                    filterPackage = null
                    filterUserId = UserHandle.myUserId()
                    logFilter = LogFilter.ALL
                }
                loadedLogs = next
                loading = false
            }
        }
    }

    private fun loadLogs(
        context: Context,
        targetFilterPkg: String?,
        targetFilterUserId: Int,
    ): LoadedLogs {
        val ownerId = ClipboardProfileHelper.ownerUserId(context)
        val profiles = ClipboardProfileHelper.activeProfiles(context)
        val manager = context.getSystemService(ClipboardAccessManager::class.java)
        val loggingEnabled = manager?.isLoggingEnabled(ownerId) ?: true
        val hostPm = context.packageManager

        val managedSystemApps = HashSet<String>()
        val entries = ArrayList<LogEntryItem>()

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
            manager?.getManagedSystemApps(userId)?.forEach { pkg ->
                managedSystemApps.add(ClipboardProfileHelper.appKey(userId, pkg))
            }
            val rawJson = manager?.getAccessLogsJson(userId) ?: "[]"
            val appInfoCache = HashMap<String, Triple<String, Drawable?, Boolean>>()
            try {
                val arr = JSONArray(rawJson)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val pkg = obj.optString("p")
                    val ts = obj.optLong("t", 0L)
                    val op = obj.optInt("o", 0)
                    if (pkg.isBlank() || ts <= 0L ||
                        (op != ClipboardAccessManager.OP_READ && op != ClipboardAccessManager.OP_WRITE)
                    ) {
                        continue
                    }
                    val allowed = obj.optBoolean("a", true)
                    val isSys = obj.optBoolean("s", false)
                    val cached = appInfoCache.getOrPut(pkg) {
                        val (label, rawIcon, installed) = resolveAppInfo(pm, pkg)
                        val badgedIcon = if (rawIcon != null && profile.spaceLabel != null) {
                            try {
                                hostPm.getUserBadgedIcon(rawIcon, profile.userHandle)
                            } catch (_: RuntimeException) {
                                rawIcon
                            }
                        } else {
                            rawIcon
                        }
                        val exempt = try {
                            manager?.isCoreExemptPackage(pkg, userId) == true
                        } catch (_: RuntimeException) {
                            true
                        }
                        Triple(label, badgedIcon, installed && !exempt)
                    }
                    entries.add(
                        LogEntryItem(
                            id = "$userId-$ts-$pkg-$op-$i",
                            userId = userId,
                            spaceLabel = profile.spaceLabel,
                            timestampMs = ts,
                            packageName = pkg,
                            appLabel = cached.first,
                            appIcon = cached.second,
                            op = op,
                            allowed = allowed,
                            isSystemApp = isSys,
                            manageable = cached.third,
                        ),
                    )
                }
            } catch (_: JSONException) {
            }
        }

        entries.sortByDescending { it.timestampMs }

        val filterUserAccessible = targetFilterPkg.isNullOrBlank() ||
            profiles.any { it.userId == targetFilterUserId }
        var filterAppLabel: String? = null
        var filterAppManageable = false
        if (!targetFilterPkg.isNullOrBlank() && filterUserAccessible) {
            val filterUserContext = try {
                if (targetFilterUserId == UserHandle.myUserId()) {
                    context
                } else {
                    context.createContextAsUser(UserHandle.of(targetFilterUserId), 0)
                }
            } catch (_: RuntimeException) {
                context
            }
            val (label, _, installed) = resolveAppInfo(filterUserContext.packageManager, targetFilterPkg)
            val space = ClipboardProfileHelper.resolveSpaceLabel(context, targetFilterUserId)
            filterAppLabel = if (space != null) "$label ($space)" else label
            val exempt = try {
                manager?.isCoreExemptPackage(targetFilterPkg, targetFilterUserId) == true
            } catch (_: RuntimeException) {
                true
            }
            filterAppManageable = installed && !exempt
        }

        return LoadedLogs(
            entries = entries,
            managedSystemApps = managedSystemApps,
            loggingEnabled = loggingEnabled,
            filterAppLabel = filterAppLabel,
            filterAppManageable = filterAppManageable,
            filterUserAccessible = filterUserAccessible,
        )
    }

    private fun resolveAppInfo(pm: PackageManager, pkg: String): Triple<String, Drawable?, Boolean> {
        return try {
            val info = pm.getApplicationInfo(pkg, 0)
            val label = pm.getApplicationLabel(info).toString().ifBlank { pkg }
            val icon = try {
                pm.getApplicationIcon(info)
            } catch (_: RuntimeException) {
                pm.defaultActivityIcon
            }
            Triple(label, icon, true)
        } catch (_: PackageManager.NameNotFoundException) {
            Triple(pkg, pm.defaultActivityIcon, false)
        } catch (_: RuntimeException) {
            Triple(pkg, pm.defaultActivityIcon, false)
        }
    }

    private fun setLoggingEnabled(enabled: Boolean) {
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
                    Toast.makeText(appContext, R.string.clipboard_save_failed, Toast.LENGTH_SHORT)
                        .show()
                }
                if (resumed) refresh()
            }
        }
    }

    private fun clearLogs() {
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
                        if (!manager.clearAccessLogs(profile.userId)) {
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

    private fun formatTimestamp(timestampMs: Long): String {
        val now = System.currentTimeMillis()
        val diff = now - timestampMs
        if (diff in 0L until DateUtils.DAY_IN_MILLIS) {
            return DateUtils.getRelativeTimeSpanString(
                timestampMs,
                now,
                DateUtils.MINUTE_IN_MILLIS,
                DateUtils.FORMAT_ABBREV_RELATIVE,
            ).toString()
        }
        return DateUtils.formatDateTime(
            this,
            timestampMs,
            DateUtils.FORMAT_SHOW_DATE or
                DateUtils.FORMAT_SHOW_TIME or
                DateUtils.FORMAT_ABBREV_MONTH,
        )
    }

    private fun matchesLogFilter(entry: LogEntryItem, filter: LogFilter): Boolean = when (filter) {
        LogFilter.ALL -> true
        LogFilter.READ -> entry.op == ClipboardAccessManager.OP_READ
        LogFilter.WRITE -> entry.op == ClipboardAccessManager.OP_WRITE
        LogFilter.DENIED -> !entry.allowed
    }

    @Composable
    private fun ClipboardLogScreen(
        loading: Boolean,
        loaded: LoadedLogs?,
        filter: LogFilter,
        filterPackage: String?,
        filterUserId: Int,
        showAllSystemApps: Boolean,
        menuExpanded: Boolean,
        showAboutDialog: Boolean,
        showClearConfirmDialog: Boolean,
        onBack: () -> Unit,
        onFilterChange: (LogFilter) -> Unit,
        onClearFilter: () -> Unit,
        onClearAppFilter: () -> Unit,
        onOpenAppPermission: (String, Int) -> Unit,
        onToggleMenu: (Boolean) -> Unit,
        onToggleLogging: (Boolean) -> Unit,
        onToggleShowAllSystemApps: () -> Unit,
        onOpenAbout: () -> Unit,
        onDismissAbout: () -> Unit,
        onOpenClearConfirm: () -> Unit,
        onDismissClearConfirm: () -> Unit,
        onConfirmClear: () -> Unit,
    ) {
        val view = LocalView.current
        val loggingEnabled = loaded?.loggingEnabled ?: true
        val activeFilterPkg = filterPackage?.takeIf { it.isNotBlank() }
        val filterDisplayLabel = loaded?.filterAppLabel ?: activeFilterPkg.orEmpty()
        val filterManageable = activeFilterPkg != null && (loaded?.filterAppManageable == true)
        val scopedEntries = remember(loaded, showAllSystemApps, activeFilterPkg, filterUserId) {
            val data = loaded ?: return@remember emptyList()
            if (activeFilterPkg != null) {
                data.entries.filter { entry ->
                    entry.packageName == activeFilterPkg && entry.userId == filterUserId
                }
            } else if (showAllSystemApps) {
                data.entries
            } else {
                data.entries.filter { entry ->
                    !entry.isSystemApp || entry.appKey in data.managedSystemApps
                }
            }
        }
        val filterCounts = remember(scopedEntries) {
            mapOf(
                LogFilter.ALL to scopedEntries.size,
                LogFilter.READ to scopedEntries.count { it.op == ClipboardAccessManager.OP_READ },
                LogFilter.WRITE to scopedEntries.count { it.op == ClipboardAccessManager.OP_WRITE },
                LogFilter.DENIED to scopedEntries.count { !it.allowed },
            )
        }
        val visibleEntries = remember(scopedEntries, filter) {
            scopedEntries.filter { matchesLogFilter(it, filter) }
        }

        PermissionSettingsScaffold(
            title = stringResource(R.string.clipboard_log_title),
            onBack = onBack,
            actions = {
                if (activeFilterPkg != null && filterManageable) {
                    IconButton(onClick = { onOpenAppPermission(activeFilterPkg, filterUserId) }) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = stringResource(
                                R.string.clipboard_notif_action_manage_permission,
                            ),
                        )
                    }
                }
                Box {
                    IconButton(onClick = { onToggleMenu(true) }) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.clipboard_log_more_options),
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { onToggleMenu(false) },
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(
                                        if (loggingEnabled) {
                                            R.string.clipboard_log_menu_disable
                                        } else {
                                            R.string.clipboard_log_menu_enable
                                        },
                                    ),
                                )
                            },
                            onClick = { onToggleLogging(!loggingEnabled) },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.clipboard_log_menu_show_all_system)) },
                            trailingIcon = if (showAllSystemApps) {
                                {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = onToggleShowAllSystemApps,
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.clipboard_log_menu_about)) },
                            onClick = onOpenAbout,
                        )
                        if (loaded != null && loaded.entries.isNotEmpty()) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.clipboard_log_menu_clear)) },
                                onClick = onOpenClearConfirm,
                            )
                        }
                    }
                }
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp),
            ) {
                if (!loggingEnabled) {
                    item(key = "logging_disabled_banner") {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.clipboard_log_disabled_banner),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                TextButton(onClick = { onToggleLogging(true) }) {
                                    Text(stringResource(R.string.clipboard_log_enable_action))
                                }
                            }
                        }
                    }
                }

                if (activeFilterPkg != null) {
                    item(key = "app_filter_banner") {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.clipboard_log_app_filter_banner,
                                        filterDisplayLabel,
                                    ),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TextButton(
                                        onClick = onClearAppFilter,
                                        colors = ButtonDefaults.textButtonColors(
                                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        ),
                                    ) {
                                        Text(stringResource(R.string.clipboard_log_view_all))
                                    }
                                    if (filterManageable) {
                                        FilledTonalButton(
                                            onClick = {
                                                onOpenAppPermission(activeFilterPkg, filterUserId)
                                            },
                                            colors = ButtonDefaults.filledTonalButtonColors(
                                                containerColor = MaterialTheme.colorScheme.primary,
                                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                            ),
                                        ) {
                                            Text(
                                                stringResource(
                                                    R.string.clipboard_notif_action_manage_permission,
                                                ),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (scopedEntries.isNotEmpty()) {
                    item(key = "log_filter_chips") {
                        val chipOptions = listOf(
                            LogFilter.ALL to stringResource(R.string.clipboard_log_filter_all),
                            LogFilter.READ to stringResource(R.string.clipboard_log_filter_read),
                            LogFilter.WRITE to stringResource(R.string.clipboard_log_filter_write),
                            LogFilter.DENIED to stringResource(R.string.clipboard_log_filter_denied),
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(items = chipOptions, key = { it.first.name }) { (chipFilter, label) ->
                                val selected = filter == chipFilter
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
                                            if (count > 0 || chipFilter == LogFilter.ALL) {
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

                if (loading && loaded == null) {
                    item(key = "loading") {
                        SettingsCardGroup {
                            SettingsPreferenceItem(
                                title = stringResource(R.string.clipboard_log_loading),
                                position = SettingsCardPosition.Single,
                                trailing = { SettingsLoadingIndicator() },
                            )
                        }
                    }
                } else if (visibleEntries.isEmpty()) {
                    item(key = "empty") {
                        val isTypeFiltered = filter != LogFilter.ALL && scopedEntries.isNotEmpty()
                        val isAppFilteredEmpty = activeFilterPkg != null && scopedEntries.isEmpty()
                        SettingsCardGroup {
                            SettingsPreferenceItem(
                                title = when {
                                    isTypeFiltered -> stringResource(R.string.clipboard_log_filtered_empty)
                                    isAppFilteredEmpty -> stringResource(
                                        R.string.clipboard_log_app_empty,
                                        filterDisplayLabel,
                                    )
                                    else -> stringResource(R.string.clipboard_log_empty)
                                },
                                position = SettingsCardPosition.Single,
                                trailing = if (isTypeFiltered) {
                                    {
                                        TextButton(onClick = onClearFilter) {
                                            Text(stringResource(R.string.clipboard_filter_clear))
                                        }
                                    }
                                } else if (isAppFilteredEmpty) {
                                    {
                                        TextButton(onClick = onClearAppFilter) {
                                            Text(stringResource(R.string.clipboard_log_view_all))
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
                        items = visibleEntries,
                        key = { _, entry -> entry.id },
                    ) { index, entry ->
                        val badgeRes = if (entry.allowed) {
                            R.string.clipboard_log_badge_allowed
                        } else {
                            R.string.clipboard_log_badge_denied
                        }
                        val opRes = if (entry.op == ClipboardAccessManager.OP_READ) {
                            R.string.clipboard_log_op_read
                        } else {
                            R.string.clipboard_log_op_write
                        }
                        val badgeContainer = if (entry.allowed) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.errorContainer
                        }
                        val badgeContent = if (entry.allowed) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onErrorContainer
                        }
                        val position = cardPositionFor(index, visibleEntries.size)
                        val shape = when (position) {
                            SettingsCardPosition.Single -> RoundedCornerShape(20.dp)
                            SettingsCardPosition.First -> RoundedCornerShape(
                                topStart = 20.dp,
                                topEnd = 20.dp,
                                bottomStart = 4.dp,
                                bottomEnd = 4.dp,
                            )
                            SettingsCardPosition.Last -> RoundedCornerShape(
                                topStart = 4.dp,
                                topEnd = 4.dp,
                                bottomStart = 20.dp,
                                bottomEnd = 20.dp,
                            )
                            SettingsCardPosition.Middle -> RoundedCornerShape(4.dp)
                        }
                        val badges = buildList {
                            if (!entry.spaceLabel.isNullOrBlank()) add(entry.spaceLabel)
                            if (entry.isSystemApp) add(stringResource(R.string.clipboard_system_app_badge))
                        }
                        val title = if (badges.isNotEmpty()) {
                            "${entry.appLabel} · ${badges.joinToString(" · ")}"
                        } else {
                            entry.appLabel
                        }

                        Box(
                            modifier = animateSettingsItem(
                                Modifier.padding(
                                    start = 16.dp,
                                    end = 16.dp,
                                    bottom = if (index == visibleEntries.lastIndex) 0.dp else 2.dp,
                                ),
                            ),
                        ) {
                            Surface(
                                shape = shape,
                                color = MaterialTheme.colorScheme.surfaceBright,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(shape)
                                    .then(
                                        if (entry.manageable) {
                                            Modifier.clickable {
                                                onOpenAppPermission(entry.packageName, entry.userId)
                                            }
                                        } else {
                                            Modifier
                                        },
                                    ),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (entry.appIcon != null) {
                                        DrawableImage(
                                            drawable = entry.appIcon,
                                            contentDescription = null,
                                            size = 36.dp,
                                        )
                                        Spacer(Modifier.width(12.dp))
                                    }
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = title,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(50),
                                                color = badgeContainer,
                                            ) {
                                                Text(
                                                    text = stringResource(badgeRes),
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontWeight = FontWeight.Medium,
                                                    ),
                                                    color = badgeContent,
                                                    modifier = Modifier.padding(
                                                        horizontal = 8.dp,
                                                        vertical = 2.dp,
                                                    ),
                                                )
                                            }
                                            Text(
                                                text = stringResource(opRes),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Text(
                                            text = "${formatTimestamp(entry.timestampMs)} · ${entry.packageName}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (entry.manageable) {
                                        SettingsChevronIcon()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showAboutDialog) {
            AlertDialog(
                onDismissRequest = onDismissAbout,
                title = {
                    HideNonSystemOverlaysInDialog()
                    Text(stringResource(R.string.clipboard_log_about_title))
                },
                text = {
                    Text(
                        text = stringResource(R.string.clipboard_log_about_message),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                },
                confirmButton = {
                    TextButton(onClick = onDismissAbout) {
                        Text(stringResource(R.string.clipboard_close))
                    }
                },
            )
        }

        if (showClearConfirmDialog) {
            AlertDialog(
                onDismissRequest = onDismissClearConfirm,
                title = {
                    HideNonSystemOverlaysInDialog()
                    Text(stringResource(R.string.clipboard_log_clear_confirm_title))
                },
                text = {
                    Text(stringResource(R.string.clipboard_log_clear_confirm_message))
                },
                confirmButton = {
                    TextButton(onClick = onConfirmClear) {
                        Text(stringResource(R.string.clipboard_log_clear_action))
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismissClearConfirm) {
                        Text(stringResource(R.string.clipboard_cancel))
                    }
                },
            )
        }
    }

    companion object {
        const val EXTRA_FILTER_PACKAGE = "org.avium.permission.extra.FILTER_PACKAGE"
        const val EXTRA_FILTER_USER_ID = "org.avium.permission.extra.FILTER_USER_ID"
    }
}
