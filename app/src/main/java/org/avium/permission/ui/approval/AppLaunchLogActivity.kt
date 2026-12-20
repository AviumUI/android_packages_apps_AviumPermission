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
package org.avium.permission.ui.approval

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.drawable.Drawable
import android.net.Uri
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
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.avium.permission.R
import org.avium.permission.store.LaunchGrantKey
import org.avium.permission.store.LaunchGrantProviderClient
import org.avium.permission.ui.clipboard.ClipboardProfileHelper
import org.avium.permission.ui.compose.AviumPermissionTheme
import org.avium.permission.ui.compose.DrawableImage
import org.avium.permission.ui.compose.HideNonSystemOverlaysInDialog
import org.avium.permission.ui.compose.PermissionSettingsScaffold
import org.avium.permission.ui.compose.SettingsCardGroup
import org.avium.permission.ui.compose.SettingsCardPosition
import org.avium.permission.ui.compose.SettingsLoadingIndicator
import org.avium.permission.ui.compose.SettingsPreferenceItem
import org.avium.permission.ui.compose.animateSettingsItem
import org.avium.permission.ui.compose.cardPositionFor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

class AppLaunchLogActivity : ComponentActivity() {

    private enum class LogFilter {
        ALL,
        ALLOWED,
        DENIED,
    }

    private data class LogEntryItem(
        val id: String,
        val timestampMs: Long,
        val callerPackage: String,
        val callerUserId: Int,
        val callerLabel: String,
        val callerSpace: String?,
        val callerIcon: Drawable?,
        val targetPackage: String,
        val targetUserId: Int,
        val targetLabel: String,
        val targetSpace: String?,
        val targetIcon: Drawable?,
        val decision: String,
        val source: String,
        val action: String,
    ) {
        val isAllowed: Boolean
            get() = decision == "allow_once" ||
                decision == "allow_always" ||
                decision == "auto_allow"
    }

    private data class LoadedLogs(
        val entries: List<LogEntryItem>,
        val loggingEnabled: Boolean,
    )

    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var generation = 0
    private var started = false
    private var owner = 0

    private var loading by mutableStateOf(false)
    private var loadedLogs by mutableStateOf<LoadedLogs?>(null)
    private var logFilter by mutableStateOf(LogFilter.ALL)
    private var showClearConfirm by mutableStateOf(false)

    private val logsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            if (started) refresh()
        }
    }

    private val profileReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            loadedLogs = null
            if (started) refresh()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        title = getString(R.string.launch_log_title)
        window.addSystemFlags(WindowManager.LayoutParams.SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS)
        owner = ClipboardProfileHelper.ownerUserId(this)
        logFilter = savedInstanceState?.getString("logFilter")
            ?.let { name -> LogFilter.entries.firstOrNull { it.name == name } }
            ?: LogFilter.ALL

        setContent {
            AviumPermissionTheme {
                AppLaunchLogScreen(
                    loading = loading,
                    loaded = loadedLogs,
                    filter = logFilter,
                    showClearConfirm = showClearConfirm,
                    onBack = { finish() },
                    onFilterChange = { logFilter = it },
                    onClearFilter = { logFilter = LogFilter.ALL },
                    onEnableLogging = { enableLogging() },
                    onRequestClear = { showClearConfirm = true },
                    onDismissClear = { showClearConfirm = false },
                    onConfirmClear = {
                        showClearConfirm = false
                        clearLogs()
                    },
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("logFilter", logFilter.name)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        started = true
        contentResolver.registerContentObserver(
            LaunchGrantProviderClient.logsUri,
            true,
            logsObserver,
            owner,
        )
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(LaunchGrantKey.SETTING_LOGGING_ENABLED),
            false,
            logsObserver,
            owner,
        )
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
        refresh()
    }

    override fun onStop() {
        started = false
        generation++
        loadedLogs = null
        contentResolver.unregisterContentObserver(logsObserver)
        try {
            unregisterReceiver(profileReceiver)
        } catch (_: IllegalArgumentException) {
        }
        super.onStop()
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
        if (!started) return
        val revision = ++generation
        val appContext = applicationContext
        loading = true
        runOnWorker {
            val next = try {
                loadLogs(appContext)
            } catch (_: RuntimeException) {
                null
            }
            mainHandler.post {
                if (!started || revision != generation) return@post
                loadedLogs = next
                loading = false
            }
        }
    }

    private fun loadLogs(context: Context): LoadedLogs {
        val profiles = ClipboardProfileHelper.activeProfiles(context)
        val accessibleUserIds = profiles.map { it.userId }.toSet()
        val loggingEnabled = LaunchGrantProviderClient.isLoggingEnabled(context, owner)
        val hostPm = context.packageManager

        val labelCache = HashMap<String, String>()
        val iconCache = HashMap<String, Drawable?>()
        val spaceCache = HashMap<Int, String?>()

        fun resolveSpace(userId: Int): String? = spaceCache.getOrPut(userId) {
            ClipboardProfileHelper.resolveSpaceLabel(context, userId)
        }

        fun resolveLabel(pkg: String, userId: Int): String {
            if (pkg.isBlank()) return "?"
            return labelCache.getOrPut("$userId:$pkg") {
                try {
                    val pm = context.createContextAsUser(UserHandle.of(userId), 0).packageManager
                    pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString().ifBlank { pkg }
                } catch (_: PackageManager.NameNotFoundException) {
                    pkg
                } catch (_: RuntimeException) {
                    pkg
                }
            }
        }

        fun resolveIcon(pkg: String, userId: Int, spaceLabel: String?): Drawable? {
            if (pkg.isBlank()) return hostPm.defaultActivityIcon
            return iconCache.getOrPut("$userId:$pkg") {
                try {
                    val handle = UserHandle.of(userId)
                    val pm = context.createContextAsUser(handle, 0).packageManager
                    val raw = pm.getApplicationIcon(pkg)
                    if (spaceLabel != null) hostPm.getUserBadgedIcon(raw, handle) else raw
                } catch (_: PackageManager.NameNotFoundException) {
                    hostPm.defaultActivityIcon
                } catch (_: RuntimeException) {
                    hostPm.defaultActivityIcon
                }
            }
        }

        val entries = ArrayList<LogEntryItem>()
        for (profile in profiles) {
            val rawLogs = LaunchGrantProviderClient.listLogs(context, profile.userId)
            for (obj in rawLogs) {
                val id = obj.optLong("id", 0L)
                val ts = obj.optLong("timestamp", 0L)
                val callerPkg = obj.optString("callerPackage", "")
                val callerUser = obj.optInt("callerUserId", profile.userId)
                val targetPkg = obj.optString("targetPackage", "")
                val targetUser = obj.optInt("targetUserId", callerUser)
                // Do not leak locked private-space entries.
                if (callerUser !in accessibleUserIds || targetUser !in accessibleUserIds) {
                    continue
                }
                val decision = obj.optString("decision", "")
                val source = obj.optString("source", "")
                val action = obj.optString("action", "")
                val callerSpace = resolveSpace(callerUser)
                val targetSpace = resolveSpace(targetUser)
                entries.add(
                    LogEntryItem(
                        id = "${profile.userId}:$id:$ts",
                        timestampMs = ts,
                        callerPackage = callerPkg,
                        callerUserId = callerUser,
                        callerLabel = resolveLabel(callerPkg, callerUser),
                        callerSpace = callerSpace,
                        callerIcon = resolveIcon(callerPkg, callerUser, callerSpace),
                        targetPackage = targetPkg,
                        targetUserId = targetUser,
                        targetLabel = resolveLabel(targetPkg, targetUser),
                        targetSpace = targetSpace,
                        targetIcon = resolveIcon(targetPkg, targetUser, targetSpace),
                        decision = decision,
                        source = source,
                        action = action,
                    ),
                )
            }
        }

        entries.sortByDescending { it.timestampMs }
        return LoadedLogs(entries = entries, loggingEnabled = loggingEnabled)
    }

    private fun enableLogging() {
        val appContext = applicationContext
        val profiles = ClipboardProfileHelper.activeProfiles(appContext)
        runOnWorker {
            var ok = true
            for (profile in profiles) {
                if (!LaunchGrantProviderClient.setLoggingEnabled(appContext, profile.userId, true)) {
                    ok = false
                }
            }
            mainHandler.post {
                if (!ok) {
                    Toast.makeText(appContext, R.string.launch_grants_toggle_failed, Toast.LENGTH_SHORT)
                        .show()
                }
                if (started) refresh()
            }
        }
    }

    private fun clearLogs() {
        val appContext = applicationContext
        val profiles = ClipboardProfileHelper.activeProfiles(appContext)
        runOnWorker {
            var ok = true
            for (profile in profiles) {
                if (!LaunchGrantProviderClient.clearLogs(appContext, profile.userId)) {
                    ok = false
                }
            }
            mainHandler.post {
                Toast.makeText(
                    appContext,
                    if (ok) R.string.launch_log_cleared else R.string.launch_log_clear_failed,
                    Toast.LENGTH_SHORT,
                ).show()
                if (started) refresh()
            }
        }
    }

    @Composable
    private fun decisionLabel(decision: String): String = stringResource(
        when (decision) {
            "allow_once" -> R.string.launch_log_decision_allow_once
            "allow_always" -> R.string.launch_log_decision_allow_always
            "deny_once" -> R.string.launch_log_decision_deny_once
            "deny_always" -> R.string.launch_log_decision_deny_always
            "auto_allow" -> R.string.launch_log_decision_auto_allow
            "auto_deny" -> R.string.launch_log_decision_auto_deny
            else -> R.string.launch_log_decision_dismiss
        },
    )

    private fun cardShapeFor(position: SettingsCardPosition): RoundedCornerShape {
        val outer = 20.dp
        val inner = 4.dp
        val top = when (position) {
            SettingsCardPosition.Single, SettingsCardPosition.First -> outer
            SettingsCardPosition.Middle, SettingsCardPosition.Last -> inner
        }
        val bottom = when (position) {
            SettingsCardPosition.Single, SettingsCardPosition.Last -> outer
            SettingsCardPosition.First, SettingsCardPosition.Middle -> inner
        }
        return RoundedCornerShape(
            topStart = top,
            topEnd = top,
            bottomStart = bottom,
            bottomEnd = bottom,
        )
    }

    @Composable
    private fun AppLaunchLogScreen(
        loading: Boolean,
        loaded: LoadedLogs?,
        filter: LogFilter,
        showClearConfirm: Boolean,
        onBack: () -> Unit,
        onFilterChange: (LogFilter) -> Unit,
        onClearFilter: () -> Unit,
        onEnableLogging: () -> Unit,
        onRequestClear: () -> Unit,
        onDismissClear: () -> Unit,
        onConfirmClear: () -> Unit,
    ) {
        val context = LocalContext.current
        val view = LocalView.current
        val allEntries = loaded?.entries.orEmpty()
        val counts = remember(allEntries) {
            mapOf(
                LogFilter.ALL to allEntries.size,
                LogFilter.ALLOWED to allEntries.count { it.isAllowed },
                LogFilter.DENIED to allEntries.count { !it.isAllowed },
            )
        }
        val visible = remember(allEntries, filter) {
            when (filter) {
                LogFilter.ALL -> allEntries
                LogFilter.ALLOWED -> allEntries.filter { it.isAllowed }
                LogFilter.DENIED -> allEntries.filter { !it.isAllowed }
            }
        }

        PermissionSettingsScaffold(
            title = stringResource(R.string.launch_log_title),
            onBack = onBack,
            actions = {
                if (allEntries.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            onRequestClear()
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = stringResource(R.string.launch_log_clear),
                        )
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
                if (loaded != null && !loaded.loggingEnabled) {
                    item(key = "logging_disabled_banner") {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.launch_log_disabled_banner),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                TextButton(onClick = onEnableLogging) {
                                    Text(stringResource(R.string.launch_log_enable_action))
                                }
                            }
                        }
                    }
                }

                if (allEntries.isNotEmpty()) {
                    item(key = "filter_chips") {
                        val chipOptions = listOf(
                            LogFilter.ALL to stringResource(R.string.launch_log_filter_all),
                            LogFilter.ALLOWED to stringResource(R.string.launch_log_filter_allowed),
                            LogFilter.DENIED to stringResource(R.string.launch_log_filter_denied),
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(items = chipOptions, key = { it.first.name }) { (chipFilter, label) ->
                                val selected = filter == chipFilter
                                val count = counts[chipFilter] ?: 0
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
                                    label = { Text("$label ($count)") },
                                )
                            }
                        }
                    }
                }

                if (loading && loaded == null) {
                    item(key = "loading") {
                        SettingsCardGroup {
                            SettingsPreferenceItem(
                                title = stringResource(R.string.launch_log_loading),
                                position = SettingsCardPosition.Single,
                                trailing = { SettingsLoadingIndicator() },
                            )
                        }
                    }
                } else if (visible.isEmpty()) {
                    item(key = "empty") {
                        SettingsCardGroup {
                            SettingsPreferenceItem(
                                title = stringResource(
                                    if (allEntries.isEmpty()) R.string.launch_log_empty
                                    else R.string.launch_log_filtered_empty,
                                ),
                                position = SettingsCardPosition.Single,
                                trailing = if (filter != LogFilter.ALL && allEntries.isNotEmpty()) {
                                    {
                                        TextButton(onClick = onClearFilter) {
                                            Text(stringResource(R.string.launch_log_filter_clear))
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
                        items = visible,
                        key = { _, item -> item.id },
                    ) { index, entry ->
                        val shape = cardShapeFor(cardPositionFor(index, visible.size))
                        val callerName = if (!entry.callerSpace.isNullOrBlank()) {
                            "${entry.callerLabel} (${entry.callerSpace})"
                        } else {
                            entry.callerLabel
                        }
                        val targetName = if (!entry.targetSpace.isNullOrBlank()) {
                            "${entry.targetLabel} (${entry.targetSpace})"
                        } else {
                            entry.targetLabel
                        }
                        val timeText = if (entry.timestampMs > 0L) {
                            DateUtils.formatDateTime(
                                context,
                                entry.timestampMs,
                                DateUtils.FORMAT_SHOW_DATE or
                                    DateUtils.FORMAT_ABBREV_MONTH or
                                    DateUtils.FORMAT_SHOW_TIME,
                            )
                        } else {
                            ""
                        }
                        val pillContainer = when {
                            entry.isAllowed -> MaterialTheme.colorScheme.primaryContainer
                            entry.decision == "dismiss" -> MaterialTheme.colorScheme.surfaceContainerHighest
                            else -> MaterialTheme.colorScheme.errorContainer
                        }
                        val pillContent = when {
                            entry.isAllowed -> MaterialTheme.colorScheme.onPrimaryContainer
                            entry.decision == "dismiss" -> MaterialTheme.colorScheme.onSurfaceVariant
                            else -> MaterialTheme.colorScheme.onErrorContainer
                        }

                        Box(
                            modifier = animateSettingsItem(
                                Modifier.padding(
                                    start = 16.dp,
                                    end = 16.dp,
                                    bottom = if (index == visible.lastIndex) 0.dp else 2.dp,
                                ),
                            ),
                        ) {
                            Surface(
                                shape = shape,
                                color = MaterialTheme.colorScheme.surfaceBright,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        if (entry.callerIcon != null) {
                                            DrawableImage(
                                                drawable = entry.callerIcon,
                                                contentDescription = null,
                                                size = 28.dp,
                                            )
                                        }
                                        Text(
                                            text = callerName,
                                            style = MaterialTheme.typography.titleSmall.copy(
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        if (entry.targetIcon != null) {
                                            DrawableImage(
                                                drawable = entry.targetIcon,
                                                contentDescription = null,
                                                size = 28.dp,
                                            )
                                        }
                                        Text(
                                            text = targetName,
                                            style = MaterialTheme.typography.titleSmall.copy(
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = pillContainer,
                                        ) {
                                            Text(
                                                text = decisionLabel(entry.decision),
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontWeight = FontWeight.SemiBold,
                                                ),
                                                color = pillContent,
                                                modifier = Modifier.padding(
                                                    horizontal = 8.dp,
                                                    vertical = 3.dp,
                                                ),
                                            )
                                        }
                                        Text(
                                            text = timeText,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }

                                    if (entry.action.isNotBlank()) {
                                        Text(
                                            text = entry.action,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showClearConfirm) {
            AlertDialog(
                onDismissRequest = onDismissClear,
                title = {
                    HideNonSystemOverlaysInDialog()
                    Text(stringResource(R.string.launch_log_clear_confirm_title))
                },
                text = {
                    Text(stringResource(R.string.launch_log_clear_confirm_message))
                },
                confirmButton = {
                    TextButton(onClick = onConfirmClear) {
                        Text(stringResource(R.string.launch_log_clear_action))
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismissClear) {
                        Text(stringResource(R.string.launch_log_cancel))
                    }
                },
            )
        }
    }
}
