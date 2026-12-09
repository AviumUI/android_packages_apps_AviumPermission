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
package org.avium.permission.ui.autostart

import android.content.BroadcastReceiver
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import org.avium.app.AutostartManager
import org.avium.permission.R
import org.avium.permission.ui.compose.AviumPermissionTheme
import org.avium.permission.ui.compose.DrawableImage
import org.avium.permission.ui.compose.HideNonSystemOverlaysInDialog
import org.avium.permission.ui.compose.PermissionSettingsScaffold
import org.avium.permission.ui.compose.SettingsCardPosition
import org.avium.permission.ui.compose.SettingsLoadingIndicator
import org.avium.permission.ui.compose.SettingsPreferenceItem
import org.avium.permission.ui.compose.SettingsSectionHeader
import org.avium.permission.ui.compose.SettingsSwitchItem
import org.avium.permission.ui.compose.animateSettingsItem
import org.avium.permission.ui.compose.cardPositionFor
import org.avium.provider.SettingsExt
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.text.Collator
import java.util.concurrent.Executors

class AutostartManagementActivity : ComponentActivity() {
    private data class AppRow(
        val packageName: String,
        val label: String,
        val icon: Drawable,
        val signer: String,
        val allowed: Boolean,
    )

    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var generation = 0
    private var resumed = false

    private var query by mutableStateOf("")
    private var filter by mutableStateOf("all")
    private var rows by mutableStateOf<List<AppRow>?>(null)
    private var loading by mutableStateOf(false)
    private var saving by mutableStateOf<Map<String, Boolean>>(emptyMap())
    private var showFilterDialog by mutableStateOf(false)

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

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        title = getString(R.string.autostart_title)
        window.addSystemFlags(WindowManager.LayoutParams.SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS)
        query = savedInstanceState?.getString("query").orEmpty()
        filter = savedInstanceState?.getString("filter") ?: "all"

        setContent {
            AviumPermissionTheme {
                AutostartManagementScreen(
                    query = query,
                    filter = filter,
                    rows = rows,
                    loading = loading,
                    saving = saving,
                    showFilterDialog = showFilterDialog,
                    onBack = { finish() },
                    onQueryChange = { query = it },
                    onOpenFilterDialog = { showFilterDialog = true },
                    onDismissFilterDialog = { showFilterDialog = false },
                    onSelectFilter = { selected ->
                        filter = selected
                        showFilterDialog = false
                    },
                    onRetry = { refresh() },
                    onToggleApp = { app, allowed -> save(app, allowed) },
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("query", query)
        outState.putString("filter", filter)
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
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(AUTOSTART_BLOCKED_PACKAGES),
            false,
            settingsObserver,
        )
        refresh()
    }

    override fun onPause() {
        resumed = false
        generation++
        showFilterDialog = false
        saving = emptyMap()
        unregisterReceiver(packageReceiver)
        contentResolver.unregisterContentObserver(settingsObserver)
        rows = null
        super.onPause()
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    private fun refresh() {
        if (!resumed) return
        val revision = ++generation
        val appContext = applicationContext
        loading = true
        worker.execute {
            val apps = try {
                loadApps(appContext)
            } catch (e: RuntimeException) {
                android.util.Log.w("AviumAutostart", "Unable to load apps", e)
                null
            }
            mainHandler.post {
                if (!resumed || revision != generation) return@post
                rows = apps
                loading = false
            }
        }
    }

    private fun loadApps(context: Context): List<AppRow> {
        val pm = context.packageManager
        val userId = UserHandle.myUserId()
        val autostartManager = context.getSystemService(AutostartManager::class.java)
        val blocked = if (autostartManager == null) {
            readBlockedPackages(context, userId)
        } else {
            emptyMap()
        }
        val bootPackages = listOf(Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED)
            .flatMap {
                pm.queryBroadcastReceivers(
                    Intent(it),
                    PackageManager.MATCH_DIRECT_BOOT_AWARE or PackageManager.MATCH_DIRECT_BOOT_UNAWARE,
                )
            }
            .mapNotNull { it.activityInfo?.packageName }
            .toSet()
        val collator = Collator.getInstance()
        return pm.getInstalledApplications(0).asSequence()
            .filter {
                !it.isSystemApp && !it.isUpdatedSystemApp && it.enabled &&
                    it.packageName in bootPackages &&
                    autostartManager?.isPackageProtected(it.packageName, userId) != true
            }
            .mapNotNull { app ->
                try {
                    val signer = appSigner(pm, app.packageName)
                    val allowed = if (autostartManager != null) {
                        !autostartManager.isAutostartBlocked(app.packageName, userId)
                    } else {
                        val stored = blocked[app.packageName]
                        stored != "*" && (signer.isEmpty() || stored != signer)
                    }
                    AppRow(
                        packageName = app.packageName,
                        label = app.loadLabel(pm).toString(),
                        icon = app.loadIcon(pm),
                        signer = signer,
                        allowed = allowed,
                    )
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                }
            }
            .toList()
            .sortedWith { a, b -> collator.compare(a.label, b.label) }
    }

    private fun save(app: AppRow, allowed: Boolean) {
        if (app.packageName in saving) return
        saving = saving + (app.packageName to allowed)
        val appContext = applicationContext
        val userId = UserHandle.myUserId()
        worker.execute {
            val saved = try {
                val pm = appContext.packageManager
                val current = pm.getApplicationInfo(app.packageName, 0)
                check(!current.isSystemApp && !current.isUpdatedSystemApp && current.enabled)
                check(app.signer.isNotEmpty() && appSigner(pm, app.packageName) == app.signer)
                val autostartManager = appContext.getSystemService(AutostartManager::class.java)
                if (autostartManager != null) {
                    autostartManager.setAutostartBlocked(app.packageName, !allowed, userId)
                } else {
                    val updated = readBlockedPackages(appContext, userId)
                    if (allowed) updated.remove(app.packageName) else updated[app.packageName] = app.signer
                    Settings.Secure.putStringForUser(
                        appContext.contentResolver,
                        AUTOSTART_BLOCKED_PACKAGES,
                        JSONObject(updated as Map<*, *>).toString(),
                        userId,
                    )
                }
            } catch (_: RuntimeException) {
                false
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
            mainHandler.post {
                saving = saving - app.packageName
                if (!resumed) return@post
                if (saved) {
                    // Apply persisted state immediately so the row glides smoothly into its
                    // new group without bouncing back before refresh() finishes.
                    rows = rows?.map { row ->
                        if (row.packageName == app.packageName) row.copy(allowed = allowed) else row
                    }
                } else {
                    Toast.makeText(
                        appContext,
                        R.string.autostart_save_failed,
                        Toast.LENGTH_LONG,
                    ).show()
                }
                refresh()
            }
        }
    }

    private fun readBlockedPackages(context: Context, userId: Int): MutableMap<String, String> {
        val encoded = Settings.Secure.getStringForUser(
            context.contentResolver,
            AUTOSTART_BLOCKED_PACKAGES,
            userId,
        ) ?: return linkedMapOf()
        return try {
            if (encoded.trimStart().startsWith("{")) {
                val packages = JSONObject(encoded)
                buildMap {
                    val keys = packages.keys()
                    while (keys.hasNext()) {
                        val packageName = keys.next()
                        val signer = packages.optString(packageName)
                        if (packageName.isNotBlank() && signer.isNotBlank()) put(packageName, signer)
                    }
                }.toMutableMap()
            } else {
                val legacy = JSONArray(encoded)
                buildMap {
                    for (index in 0 until legacy.length()) {
                        val packageName = legacy.optString(index)
                        if (packageName.isNotBlank()) put(packageName, "*")
                    }
                }.toMutableMap()
            }
        } catch (_: JSONException) {
            linkedMapOf()
        }
    }

    private fun appSigner(pm: PackageManager, packageName: String): String = try {
        val signers = pm.getPackageInfo(
            packageName,
            PackageManager.GET_SIGNING_CERTIFICATES,
        ).signingInfo?.apkContentsSigners
        if (signers.isNullOrEmpty()) ""
        else android.util.PackageUtils.computeSignaturesSha256Digest(signers)
    } catch (_: PackageManager.NameNotFoundException) {
        ""
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun AutostartManagementScreen(
        query: String,
        filter: String,
        rows: List<AppRow>?,
        loading: Boolean,
        saving: Map<String, Boolean>,
        showFilterDialog: Boolean,
        onBack: () -> Unit,
        onQueryChange: (String) -> Unit,
        onOpenFilterDialog: () -> Unit,
        onDismissFilterDialog: () -> Unit,
        onSelectFilter: (String) -> Unit,
        onRetry: () -> Unit,
        onToggleApp: (AppRow, Boolean) -> Unit,
    ) {
        val focusManager = LocalFocusManager.current
        val fastEffects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        val fastSpatial = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
        val filterLabel = stringResource(
            when (filter) {
                "allowed" -> R.string.autostart_allowed
                "blocked" -> R.string.autostart_blocked
                else -> R.string.autostart_all
            }
        )
        val trimmedQuery = query.trim()
        val matching = rows?.filter {
            (it.label.contains(trimmedQuery, ignoreCase = true) ||
                it.packageName.contains(trimmedQuery, ignoreCase = true)) && when (filter) {
                "allowed" -> it.signer.isNotEmpty() && it.allowed
                "blocked" -> it.signer.isNotEmpty() && !it.allowed
                else -> true
            }
        }
        val grouped = matching
            ?.groupBy {
                if (it.signer.isEmpty()) "unknown"
                else if (it.allowed) "allowed"
                else "blocked"
            }
            ?.toSortedMap()
            .orEmpty()
        val hasStatusRow = rows == null || matching.isNullOrEmpty()

        PermissionSettingsScaffold(
            title = stringResource(R.string.autostart_title),
            onBack = onBack,
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                TextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    singleLine = true,
                    shape = RoundedCornerShape(28.dp),
                    placeholder = { Text(stringResource(R.string.autostart_filter_hint)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = null,
                        )
                    },
                    trailingIcon = {
                        AnimatedVisibility(
                            visible = query.isNotEmpty(),
                            enter = fadeIn(fastEffects) + scaleIn(
                                initialScale = 0.7f,
                                animationSpec = fastSpatial,
                            ),
                            exit = fadeOut(fastEffects) + scaleOut(
                                targetScale = 0.7f,
                                animationSpec = fastSpatial,
                            ),
                        ) {
                            IconButton(onClick = { onQueryChange("") }) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = null,
                                )
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceBright,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceBright,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                    ),
                )

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                ) {
                    item(key = "header_summary") {
                        Box(
                            modifier = animateSettingsItem(
                                Modifier
                                    .padding(horizontal = 16.dp)
                                    .padding(bottom = 2.dp),
                            ),
                        ) {
                            SettingsPreferenceItem(
                                title = stringResource(R.string.autostart_summary),
                                summary = stringResource(R.string.autostart_restart_notice),
                                position = SettingsCardPosition.First,
                            )
                        }
                    }
                    item(key = "header_status_filter") {
                        Box(
                            modifier = animateSettingsItem(
                                Modifier
                                    .padding(horizontal = 16.dp)
                                    .padding(bottom = if (hasStatusRow) 2.dp else 0.dp),
                            ),
                        ) {
                            SettingsPreferenceItem(
                                title = stringResource(R.string.autostart_status_filter),
                                summary = filterLabel,
                                position = if (hasStatusRow) SettingsCardPosition.Middle
                                    else SettingsCardPosition.Last,
                                onClick = onOpenFilterDialog,
                            )
                        }
                    }
                    if (hasStatusRow) {
                        item(key = "header_status_row") {
                            Box(
                                modifier = animateSettingsItem(
                                    Modifier.padding(horizontal = 16.dp),
                                ),
                            ) {
                                if (rows == null) {
                                    SettingsPreferenceItem(
                                        title = stringResource(
                                            if (loading) R.string.autostart_loading
                                            else R.string.autostart_retry
                                        ),
                                        summary = if (loading) null
                                            else stringResource(R.string.autostart_load_failed),
                                        position = SettingsCardPosition.Last,
                                        onClick = if (loading) null else onRetry,
                                        trailing = if (loading) {
                                            { SettingsLoadingIndicator() }
                                        } else null,
                                    )
                                } else {
                                    SettingsPreferenceItem(
                                        title = stringResource(
                                            if (rows.isEmpty()) R.string.autostart_no_receivers
                                            else R.string.autostart_no_matches
                                        ),
                                        position = SettingsCardPosition.Last,
                                    )
                                }
                            }
                        }
                    }

                    grouped.forEach { (state, group) ->
                        item(key = "section:$state") {
                            val stateLabel = stringResource(
                                when (state) {
                                    "allowed" -> R.string.autostart_allowed
                                    "blocked" -> R.string.autostart_blocked
                                    else -> R.string.autostart_unknown
                                }
                            )
                            SettingsSectionHeader(
                                title = stringResource(
                                    R.string.autostart_group_count,
                                    stateLabel,
                                    group.size,
                                ),
                                modifier = animateSettingsItem(),
                            )
                        }
                        itemsIndexed(
                            items = group,
                            key = { _, app -> "autostart:${app.packageName}" },
                        ) { index, app ->
                            val pendingAllowed = saving[app.packageName]
                            val isSaving = pendingAllowed != null
                            Box(
                                modifier = animateSettingsItem(
                                    Modifier
                                        .padding(horizontal = 16.dp)
                                        .padding(bottom = if (index < group.lastIndex) 2.dp else 0.dp),
                                ),
                            ) {
                                SettingsSwitchItem(
                                    title = app.label,
                                    summary = when {
                                        isSaving -> stringResource(R.string.autostart_saving)
                                        app.signer.isEmpty() -> stringResource(R.string.autostart_signer_unknown)
                                        else -> app.packageName
                                    },
                                    checked = pendingAllowed ?: app.allowed,
                                    enabled = app.signer.isNotEmpty() && !isSaving,
                                    position = cardPositionFor(index, group.size),
                                    icon = {
                                        DrawableImage(
                                            drawable = app.icon,
                                            contentDescription = null,
                                            size = 40.dp,
                                        )
                                    },
                                    onCheckedChange = { allowed -> onToggleApp(app, allowed) },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (showFilterDialog) {
            val options = listOf(
                "all" to R.string.autostart_all,
                "allowed" to R.string.autostart_allowed,
                "blocked" to R.string.autostart_blocked,
            )
            AlertDialog(
                onDismissRequest = onDismissFilterDialog,
                title = {
                    HideNonSystemOverlaysInDialog()
                    Text(stringResource(R.string.autostart_status_filter))
                },
                text = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        options.forEach { (value, labelRes) ->
                            val selected = filter == value
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = selected,
                                        role = Role.RadioButton,
                                        onClick = { onSelectFilter(value) },
                                    )
                                    .padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = null,
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = stringResource(labelRes),
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = onDismissFilterDialog) {
                        Text(stringResource(android.R.string.cancel))
                    }
                },
            )
        }
    }

    companion object {
        private const val AUTOSTART_BLOCKED_PACKAGES =
            SettingsExt.Secure.AVIUM_AUTOSTART_BLOCKED_PACKAGES
    }
}
