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

import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.avium.appselector.AppProfileTab
import org.avium.appselector.AppSelectionBehavior
import org.avium.appselector.AppSelectorConfig
import org.avium.appselector.AppSelectorScreen
import org.avium.appselector.AppSelectorStyle
import org.avium.permission.R
import org.avium.permission.ui.compose.AviumPermissionTheme
import org.avium.permission.ui.compose.PermissionSettingsScaffold
import java.util.concurrent.Executors

class SensorBlockAppSelectorActivity : ComponentActivity() {

    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var resumed = false
    private var saveGeneration = 0

    private var currentMode by mutableStateOf(SensorBlockStore.MODE_FIRST_7_SECONDS)
    private var appConfigs by mutableStateOf<Map<String, String>>(emptyMap())

    private val settingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (resumed) reloadConfigs()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        title = getString(R.string.disable_sensor_apps_title)
        window.addSystemFlags(WindowManager.LayoutParams.SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS)
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN,
        )
        currentMode = savedInstanceState?.getString(STATE_MODE) ?: SensorBlockStore.MODE_FIRST_7_SECONDS
        appConfigs = SensorBlockStore.loadAppConfigs(applicationContext)

        setContent {
            AviumPermissionTheme {
                SensorBlockAppSelectorScreen(
                    currentMode = currentMode,
                    appConfigs = appConfigs,
                    onModeSelected = { currentMode = it },
                    onModeAppsChanged = { mode, selectedPackages ->
                        updateModeApps(mode, selectedPackages)
                    },
                    onBack = { finish() },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        contentResolver.registerContentObserver(
            SensorBlockStore.blacklistUri,
            false,
            settingsObserver,
        )
        reloadConfigs()
    }

    override fun onPause() {
        resumed = false
        contentResolver.unregisterContentObserver(settingsObserver)
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_MODE, currentMode)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    private fun reloadConfigs() {
        val revision = saveGeneration
        val appContext = applicationContext
        worker.execute {
            val loaded = SensorBlockStore.loadAppConfigs(appContext)
            mainHandler.post {
                if (resumed && saveGeneration == revision) {
                    appConfigs = loaded
                }
            }
        }
    }

    private fun updateModeApps(mode: String, selectedPackages: List<String>) {
        val updated = SensorBlockStore.updateModeSelection(appConfigs, mode, selectedPackages)
        if (updated == appConfigs) return
        val revision = ++saveGeneration
        appConfigs = updated
        val appContext = applicationContext
        worker.execute {
            val saved = SensorBlockStore.saveAppConfigs(appContext, updated)
            if (!saved) {
                val fallback = SensorBlockStore.loadAppConfigs(appContext)
                mainHandler.post {
                    if (resumed && saveGeneration == revision) {
                        appConfigs = fallback
                        Toast.makeText(
                            this@SensorBlockAppSelectorActivity,
                            R.string.disable_sensor_save_failed,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun SensorBlockAppSelectorScreen(
        currentMode: String,
        appConfigs: Map<String, String>,
        onModeSelected: (String) -> Unit,
        onModeAppsChanged: (String, List<String>) -> Unit,
        onBack: () -> Unit,
    ) {
        val view = LocalView.current
        val mode1Count = remember(appConfigs) {
            appConfigs.values.count { it == SensorBlockStore.MODE_FIRST_7_SECONDS }
        }
        val mode2Count = remember(appConfigs) {
            appConfigs.values.count { it == SensorBlockStore.MODE_ALWAYS }
        }
        val selectedForMode = remember(appConfigs, currentMode) {
            appConfigs.entries
                .asSequence()
                .filter { it.value == currentMode }
                .map { it.key }
                .toList()
        }
        val modes = listOf(
            Triple(SensorBlockStore.MODE_FIRST_7_SECONDS, R.string.sensor_mode_1_title, mode1Count),
            Triple(SensorBlockStore.MODE_ALWAYS, R.string.sensor_mode_2_title, mode2Count),
        )
        val fastEffects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        val selectorConfig = remember {
            AppSelectorConfig(
                style = AppSelectorStyle.EMBEDDED,
                behavior = AppSelectionBehavior.MultiSelect(
                    maxCount = null,
                    allowReorder = false,
                    matchByPackageName = true,
                ),
                profiles = listOf(AppProfileTab.MAIN),
                showPackageName = true,
                showSearchBar = true,
                showAlphabetRail = true,
                selectedBadgeFormatter = { count, _ ->
                    if (count > 0) getString(R.string.disable_sensor_summary_selected, count) else null
                },
            )
        }

        PermissionSettingsScaffold(
            title = stringResource(R.string.disable_sensor_apps_title),
            onBack = onBack,
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    modes.forEachIndexed { index, (modeId, labelRes, count) ->
                        val baseLabel = stringResource(labelRes)
                        val label = if (count > 0) {
                            stringResource(R.string.sensor_mode_tab_count, baseLabel, count)
                        } else {
                            baseLabel
                        }
                        SegmentedButton(
                            selected = currentMode == modeId,
                            onClick = {
                                if (currentMode != modeId) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    onModeSelected(modeId)
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = modes.size,
                            ),
                            colors = SegmentedButtonDefaults.colors(
                                activeContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                                activeContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                inactiveContainerColor = MaterialTheme.colorScheme.surfaceBright,
                                inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                activeBorderColor = MaterialTheme.colorScheme.outlineVariant,
                                inactiveBorderColor = MaterialTheme.colorScheme.outlineVariant,
                            ),
                            label = {
                                Text(
                                    text = label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                }

                AnimatedContent(
                    targetState = currentMode,
                    transitionSpec = { fadeIn(fastEffects) togetherWith fadeOut(fastEffects) },
                    label = "sensorModeDescription",
                ) { mode ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(
                                    if (mode == SensorBlockStore.MODE_FIRST_7_SECONDS) {
                                        R.string.sensor_mode_1_summary
                                    } else {
                                        R.string.sensor_mode_2_summary
                                    },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                AppSelectorScreen(
                    config = selectorConfig,
                    selectedKeys = selectedForMode,
                    onSelectionChanged = { updated ->
                        onModeAppsChanged(currentMode, updated)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
            }
        }
    }

    companion object {
        private const val STATE_MODE = "mode"
    }
}
