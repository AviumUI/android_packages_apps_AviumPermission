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
package org.avium.permission.ui.sensor

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.avium.permission.R
import org.avium.permission.ui.compose.AviumPermissionTheme
import org.avium.permission.ui.compose.PermissionSettingsScaffold
import org.avium.permission.ui.compose.SettingsCardPosition
import org.avium.permission.ui.compose.SettingsLoadingIndicator
import org.avium.permission.ui.compose.SettingsPreferenceItem
import org.avium.permission.ui.compose.SettingsSectionHeader
import org.avium.permission.ui.compose.SettingsSwitchItem
import org.avium.permission.ui.compose.animateSettingsItem
import org.avium.permission.ui.compose.cardPositionFor
import java.util.concurrent.Executors

class SensorPermissionsActivity : ComponentActivity() {
    private data class SensorPermission(
        val name: String,
        val label: Int,
        val granted: Boolean,
    )

    private data class AppRow(
        val packageName: String,
        val label: String,
        val permissions: List<SensorPermission>,
    )

    private data class SensorPermissionName(val name: String, val label: Int)

    private val worker = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var generation = 0
    private var resumed = false
    private var userId = 0

    private var loading by mutableStateOf(true)
    private var rows by mutableStateOf<List<AppRow>?>(null)
    private var pendingChanges by mutableStateOf<Map<String, Boolean>>(emptyMap())

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (resumed) refresh()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        title = getString(R.string.sensor_permissions_title)
        window.addSystemFlags(WindowManager.LayoutParams.SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS)
        userId = UserHandle.myUserId()

        setContent {
            AviumPermissionTheme {
                SensorPermissionsScreen(
                    loading = loading,
                    rows = rows,
                    pendingChanges = pendingChanges,
                    onBack = { finish() },
                    onTogglePermission = { packageName, permissionName, grant ->
                        togglePermission(packageName, permissionName, grant)
                    },
                )
            }
        }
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
        refresh()
    }

    override fun onPause() {
        resumed = false
        generation++
        pendingChanges = emptyMap()
        unregisterReceiver(packageReceiver)
        super.onPause()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun refresh() {
        val revision = ++generation
        val appContext = applicationContext
        userId = UserHandle.myUserId()
        if (rows == null) {
            loading = true
        }
        worker.execute {
            val apps = try {
                loadApps(appContext)
            } catch (_: RuntimeException) {
                null
            }
            handler.post {
                if (!resumed || generation != revision) return@post
                rows = apps
                loading = false
            }
        }
    }

    private fun loadApps(context: Context): List<AppRow> {
        val pm = context.packageManager
        val sensors = listOf(
            SensorPermissionName(Manifest.permission.BODY_SENSORS, R.string.sensor_permission_body),
            SensorPermissionName(
                Manifest.permission.BODY_SENSORS_BACKGROUND,
                R.string.sensor_permission_body_background,
            ),
            SensorPermissionName(
                Manifest.permission.ACTIVITY_RECOGNITION,
                R.string.sensor_permission_activity,
            ),
        )
        return pm.getInstalledApplications(0)
            .asSequence()
            .filter { !it.isSystemApp && it.enabled }
            .mapNotNull { app ->
                val info = try {
                    pm.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
                } catch (_: PackageManager.NameNotFoundException) {
                    return@mapNotNull null
                }
                val requested = info.requestedPermissions?.toSet().orEmpty()
                val permissions = sensors.filter { it.name in requested }.map { sensor ->
                    SensorPermission(
                        name = sensor.name,
                        label = sensor.label,
                        granted = pm.checkPermission(sensor.name, app.packageName) ==
                            PackageManager.PERMISSION_GRANTED,
                    )
                }
                if (permissions.isEmpty()) null
                else AppRow(
                    packageName = app.packageName,
                    label = app.loadLabel(pm).toString(),
                    permissions = permissions,
                )
            }
            .sortedBy { it.label.lowercase() }
            .toList()
    }

    private fun togglePermission(packageName: String, permissionName: String, grant: Boolean) {
        val key = "$packageName:$permissionName"
        if (key in pendingChanges) return
        pendingChanges = pendingChanges + (key to grant)
        val appContext = applicationContext
        val targetUser = userId
        worker.execute {
            val changed = try {
                if (grant) {
                    appContext.packageManager.grantRuntimePermission(
                        packageName,
                        permissionName,
                        UserHandle.of(targetUser),
                    )
                } else {
                    appContext.packageManager.revokeRuntimePermission(
                        packageName,
                        permissionName,
                        UserHandle.of(targetUser),
                    )
                }
                true
            } catch (_: Exception) {
                false
            }
            handler.post {
                pendingChanges = pendingChanges - key
                if (!resumed) return@post
                if (changed) {
                    rows = rows?.map { app ->
                        if (app.packageName != packageName) app
                        else app.copy(
                            permissions = app.permissions.map { sensor ->
                                if (sensor.name == permissionName) sensor.copy(granted = grant)
                                else sensor
                            },
                        )
                    }
                } else {
                    Toast.makeText(
                        this@SensorPermissionsActivity,
                        R.string.sensor_permission_change_failed,
                        Toast.LENGTH_LONG,
                    ).show()
                }
                refresh()
            }
        }
    }

    @Composable
    private fun SensorPermissionsScreen(
        loading: Boolean,
        rows: List<AppRow>?,
        pendingChanges: Map<String, Boolean>,
        onBack: () -> Unit,
        onTogglePermission: (String, String, Boolean) -> Unit,
    ) {
        val showStatus = (loading && rows == null) || rows.isNullOrEmpty()
        PermissionSettingsScaffold(
            title = stringResource(R.string.sensor_permissions_title),
            onBack = onBack,
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
            ) {
                item(key = "header_explanation") {
                    Box(
                        modifier = animateSettingsItem(
                            Modifier
                                .padding(horizontal = 16.dp)
                                .padding(bottom = if (showStatus) 2.dp else 0.dp),
                        ),
                    ) {
                        SettingsPreferenceItem(
                            title = stringResource(R.string.sensor_permissions_explanation),
                            position = if (showStatus) SettingsCardPosition.First
                                else SettingsCardPosition.Single,
                        )
                    }
                }
                if (showStatus) {
                    item(key = "header_status") {
                        Box(
                            modifier = animateSettingsItem(
                                Modifier.padding(horizontal = 16.dp),
                            ),
                        ) {
                            if (loading && rows == null) {
                                SettingsPreferenceItem(
                                    title = stringResource(R.string.sensor_permissions_loading),
                                    position = SettingsCardPosition.Last,
                                    trailing = { SettingsLoadingIndicator() },
                                )
                            } else {
                                SettingsPreferenceItem(
                                    title = stringResource(
                                        if (rows == null) R.string.autostart_load_failed
                                        else R.string.sensor_permissions_empty
                                    ),
                                    position = SettingsCardPosition.Last,
                                )
                            }
                        }
                    }
                }

                rows.orEmpty().forEach { app ->
                    item(key = "section:${app.packageName}") {
                        SettingsSectionHeader(
                            title = app.label,
                            modifier = animateSettingsItem(),
                        )
                    }
                    itemsIndexed(
                        items = app.permissions,
                        key = { _, sensor -> "sensor:${app.packageName}:${sensor.name}" },
                    ) { index, sensor ->
                        val changeKey = "${app.packageName}:${sensor.name}"
                        val pendingGrant = pendingChanges[changeKey]
                        Box(
                            modifier = animateSettingsItem(
                                Modifier
                                    .padding(horizontal = 16.dp)
                                    .padding(bottom = if (index < app.permissions.lastIndex) 2.dp else 0.dp),
                            ),
                        ) {
                            SettingsSwitchItem(
                                title = stringResource(sensor.label),
                                summary = app.packageName,
                                checked = pendingGrant ?: sensor.granted,
                                enabled = pendingGrant == null,
                                position = cardPositionFor(index, app.permissions.size),
                                onCheckedChange = { grant ->
                                    onTogglePermission(app.packageName, sensor.name, grant)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
