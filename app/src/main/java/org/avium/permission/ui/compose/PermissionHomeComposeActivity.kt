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
package org.avium.permission.ui.compose

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.avium.permission.R
import org.avium.permission.ui.approval.AppLaunchGrantsActivity
import org.avium.permission.ui.autostart.AutostartManagementActivity
import org.avium.permission.ui.clipboard.ClipboardManagementActivity
import org.avium.permission.ui.sensor.SensorPermissionsActivity

class PermissionHomeComposeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        title = getString(R.string.app_name)
        setContent {
            AviumPermissionTheme {
                PermissionHomeScreen { target -> startActivity(Intent(this, target)) }
            }
        }
    }
}

@Composable
internal fun PermissionHomeScreen(open: (Class<out Activity>) -> Unit) {
    PermissionSettingsScaffold(
        title = stringResource(R.string.app_name),
        showBackButton = false,
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
        ) {
            item(key = "home_entries") {
                SettingsCardGroup {
                    SettingsPreferenceItem(
                        title = stringResource(R.string.launch_grants_title),
                        summary = stringResource(R.string.launch_grants_summary),
                        position = SettingsCardPosition.First,
                        onClick = { open(AppLaunchGrantsActivity::class.java) },
                        trailing = { SettingsChevronIcon() },
                    )
                    SettingsPreferenceItem(
                        title = stringResource(R.string.autostart_title),
                        summary = stringResource(R.string.autostart_summary),
                        position = SettingsCardPosition.Middle,
                        onClick = { open(AutostartManagementActivity::class.java) },
                        trailing = { SettingsChevronIcon() },
                    )
                    SettingsPreferenceItem(
                        title = stringResource(R.string.sensor_permissions_title),
                        summary = stringResource(R.string.sensor_permissions_summary),
                        position = SettingsCardPosition.Middle,
                        onClick = { open(SensorPermissionsActivity::class.java) },
                        trailing = { SettingsChevronIcon() },
                    )
                    SettingsPreferenceItem(
                        title = stringResource(R.string.clipboard_title),
                        summary = stringResource(R.string.clipboard_summary),
                        position = SettingsCardPosition.Last,
                        onClick = { open(ClipboardManagementActivity::class.java) },
                        trailing = { SettingsChevronIcon() },
                    )
                }
            }
        }
    }
}
