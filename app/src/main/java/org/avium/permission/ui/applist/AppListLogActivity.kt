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
import android.content.pm.PackageManager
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import org.avium.permission.ui.compose.SettingsLoadingIndicator
import org.avium.permission.ui.compose.SettingsPreferenceItem
import org.avium.permission.ui.compose.animateSettingsItem
import org.avium.permission.ui.compose.cardPositionFor
import org.json.JSONArray
import org.json.JSONException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

class AppListLogActivity : ComponentActivity() {

    private data class LogEntryItem(
        val id: String,
        val userId: Int,
        val spaceLabel: String?,
        val packageName: String,
        val appLabel: String,
        val appIcon: Drawable?,
        val timestampMs: Long,
        val api: String,
        val mode: Int,
        val total: Int,
        val returned: Int,
    )

    private data class LoadedLogs(
        val entries: List<LogEntryItem>,
        val loggingEnabled: Boolean,
    )

    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var generation = 0
    private var resumed = false
    private var profileReceiverRegistered = false

    private var loading by mutableStateOf(false)
    private var loadedLogs by mutableStateOf<LoadedLogs?>(null)
    private var showClearConfirmDialog by mutableStateOf(false)

    private val profileReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            loadedLogs = null
            if (resumed) refresh()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        title = getString(R.string.app_list_log_title)
        window.addSystemFlags(WindowManager.LayoutParams.SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS)

        setContent {
            AviumPermissionTheme {
                AppListLogScreen(
                    loading = loading,
                    loaded = loadedLogs,
                    showClearConfirm = showClearConfirmDialog,
                    onBack = { finish() },
                    onEnableLogging = { enableLogging() },
                    onRequestClear = { showClearConfirmDialog = true },
                    onDismissClear = { showClearConfirmDialog = false },
                    onConfirmClear = {
                        showClearConfirmDialog = false
                        clearLogs()
                    },
                )
            }
        }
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
        refresh()
    }

    override fun onPause() {
        resumed = false
        generation++
        loadedLogs = null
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
                loadLogs(appContext)
            } catch (_: RuntimeException) {
                null
            }
            mainHandler.post {
                if (!resumed || revision != generation) return@post
                loadedLogs = next
                loading = false
            }
        }
    }

    private fun loadLogs(context: Context): LoadedLogs {
        val ownerId = ClipboardProfileHelper.ownerUserId(context)
        val profiles = ClipboardProfileHelper.activeProfiles(context)
        val manager = context.getSystemService(AppListAccessManager::class.java)
        val loggingEnabled = try {
            manager?.isLoggingEnabled(ownerId) ?: true
        } catch (_: RuntimeException) {
            true
        }
        val hostPm = context.packageManager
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
            val labelCache = HashMap<String, String>()
            val iconCache = HashMap<String, Drawable?>()

            val raw = try {
                manager?.getAccessLogsJson(userId).orEmpty()
            } catch (_: RuntimeException) {
                ""
            }
            if (raw.isBlank()) continue
            try {
                val array = JSONArray(raw)
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val pkg = obj.optString("pkg")
                    if (pkg.isBlank()) continue
                    val ts = obj.optLong("ts", 0L)
                    val api = obj.optString("api", "")
                    val mode = obj.optInt("mode", AppListAccessManager.MODE_FILTERED)
                    val total = obj.optInt("total", 0)
                    val returned = obj.optInt("returned", 0)

                    val appLabel = labelCache.getOrPut(pkg) {
                        try {
                            val info = pm.getApplicationInfo(pkg, 0)
                            info.loadLabel(pm).toString().ifBlank { pkg }
                        } catch (_: PackageManager.NameNotFoundException) {
                            pkg
                        } catch (_: RuntimeException) {
                            pkg
                        }
                    }
                    val appIcon = iconCache.getOrPut(pkg) {
                        try {
                            val rawIcon = pm.getApplicationIcon(pkg)
                            if (profile.spaceLabel != null) {
                                hostPm.getUserBadgedIcon(rawIcon, profile.userHandle)
                            } else {
                                rawIcon
                            }
                        } catch (_: PackageManager.NameNotFoundException) {
                            pm.defaultActivityIcon
                        } catch (_: RuntimeException) {
                            pm.defaultActivityIcon
                        }
                    }

                    entries.add(
                        LogEntryItem(
                            id = "$userId:$ts:$i:$pkg",
                            userId = userId,
                            spaceLabel = profile.spaceLabel,
                            packageName = pkg,
                            appLabel = appLabel,
                            appIcon = appIcon,
                            timestampMs = ts,
                            api = api,
                            mode = mode,
                            total = total,
                            returned = returned,
                        ),
                    )
                }
            } catch (_: JSONException) {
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
            try {
                val manager = appContext.getSystemService(AppListAccessManager::class.java)
                if (manager == null) {
                    ok = false
                } else {
                    for (profile in profiles) {
                        if (!manager.setLoggingEnabled(true, profile.userId)) {
                            ok = false
                        }
                    }
                }
            } catch (_: RuntimeException) {
                ok = false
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

    private fun clearLogs() {
        val appContext = applicationContext
        val profiles = ClipboardProfileHelper.activeProfiles(appContext)
        runOnWorker {
            var ok = true
            try {
                val manager = appContext.getSystemService(AppListAccessManager::class.java)
                if (manager == null) {
                    ok = false
                } else {
                    for (profile in profiles) {
                        if (!manager.clearAccessLogs(profile.userId)) {
                            ok = false
                        }
                    }
                }
            } catch (_: RuntimeException) {
                ok = false
            }
            mainHandler.post {
                Toast.makeText(
                    appContext,
                    if (ok) R.string.app_list_log_cleared else R.string.app_list_log_clear_failed,
                    Toast.LENGTH_SHORT,
                ).show()
                if (resumed) refresh()
            }
        }
    }

    @Composable
    private fun modeBadgeLabel(mode: Int): String = stringResource(
        when (mode) {
            AppListAccessManager.MODE_ALLOW_ALL -> R.string.app_list_mode_allow_all
            AppListAccessManager.MODE_DENY -> R.string.app_list_mode_deny
            else -> R.string.app_list_mode_filtered
        },
    )

    @Composable
    private fun AppListLogScreen(
        loading: Boolean,
        loaded: LoadedLogs?,
        showClearConfirm: Boolean,
        onBack: () -> Unit,
        onEnableLogging: () -> Unit,
        onRequestClear: () -> Unit,
        onDismissClear: () -> Unit,
        onConfirmClear: () -> Unit,
    ) {
        val context = LocalContext.current
        val view = LocalView.current
        val entries = loaded?.entries.orEmpty()

        PermissionSettingsScaffold(
            title = stringResource(R.string.app_list_log_title),
            onBack = onBack,
            actions = {
                if (entries.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            onRequestClear()
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = stringResource(R.string.app_list_log_clear),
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
                                    text = stringResource(R.string.app_list_log_disabled_banner),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                TextButton(onClick = onEnableLogging) {
                                    Text(stringResource(R.string.app_list_log_enable_action))
                                }
                            }
                        }
                    }
                }

                if (loading && loaded == null) {
                    item(key = "loading") {
                        SettingsCardGroup {
                            SettingsPreferenceItem(
                                title = stringResource(R.string.app_list_log_loading),
                                position = SettingsCardPosition.Single,
                                trailing = { SettingsLoadingIndicator() },
                            )
                        }
                    }
                } else if (entries.isEmpty()) {
                    item(key = "empty") {
                        SettingsCardGroup {
                            SettingsPreferenceItem(
                                title = stringResource(R.string.app_list_log_empty),
                                position = SettingsCardPosition.Single,
                            )
                        }
                    }
                } else {
                    itemsIndexed(
                        items = entries,
                        key = { _, item -> item.id },
                    ) { index, entry ->
                        val title = if (!entry.spaceLabel.isNullOrBlank()) {
                            "${entry.appLabel} · ${entry.spaceLabel}"
                        } else {
                            entry.appLabel
                        }
                        val timeStr = if (entry.timestampMs > 0L) {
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
                        val modeStr = modeBadgeLabel(entry.mode)
                        val returnedStr = stringResource(
                            R.string.app_list_log_returned_format,
                            entry.returned,
                            entry.total,
                        )
                        val detailLine = stringResource(
                            R.string.app_list_log_detail_format,
                            modeStr,
                            returnedStr,
                            timeStr,
                        )
                        val summary = if (entry.api.isNotBlank()) {
                            "${entry.api}\n$detailLine"
                        } else {
                            detailLine
                        }
                        val badgeContainer = when (entry.mode) {
                            AppListAccessManager.MODE_DENY -> MaterialTheme.colorScheme.errorContainer
                            AppListAccessManager.MODE_ALLOW_ALL -> MaterialTheme.colorScheme.primaryContainer
                            else -> MaterialTheme.colorScheme.secondaryContainer
                        }
                        val badgeContent = when (entry.mode) {
                            AppListAccessManager.MODE_DENY -> MaterialTheme.colorScheme.onErrorContainer
                            AppListAccessManager.MODE_ALLOW_ALL -> MaterialTheme.colorScheme.onPrimaryContainer
                            else -> MaterialTheme.colorScheme.onSecondaryContainer
                        }

                        Box(
                            modifier = animateSettingsItem(
                                Modifier.padding(
                                    start = 16.dp,
                                    end = 16.dp,
                                    bottom = if (index == entries.lastIndex) 0.dp else 2.dp,
                                ),
                            ),
                        ) {
                            SettingsPreferenceItem(
                                title = title,
                                summary = summary,
                                position = cardPositionFor(index, entries.size),
                                icon = entry.appIcon?.let { icon ->
                                    {
                                        DrawableImage(
                                            drawable = icon,
                                            contentDescription = null,
                                            size = 36.dp,
                                        )
                                    }
                                },
                                trailing = {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = badgeContainer,
                                    ) {
                                        Text(
                                            text = "${entry.returned}/${entry.total}",
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = badgeContent,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(
                                                horizontal = 8.dp,
                                                vertical = 4.dp,
                                            ),
                                        )
                                    }
                                },
                            )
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
                    Text(stringResource(R.string.app_list_log_clear_confirm_title))
                },
                text = {
                    Text(stringResource(R.string.app_list_log_clear_confirm_message))
                },
                confirmButton = {
                    TextButton(onClick = onConfirmClear) {
                        Text(stringResource(R.string.app_list_log_clear_action))
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismissClear) {
                        Text(stringResource(R.string.app_list_cancel))
                    }
                },
            )
        }
    }
}
