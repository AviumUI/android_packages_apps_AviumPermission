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

import android.content.Context
import android.net.Uri
import android.os.SystemProperties
import android.provider.Settings
import android.util.Log

internal object SensorBlockStore {
    private const val TAG = "SensorBlockStore"

    const val DISABLE_SENSOR_PROP = "persist.avium.disablesensor"
    const val SHAKE_SENSORS_BLACKLIST_KEY = "shake_sensors_blacklist_config"
    const val MODE_FIRST_7_SECONDS = "1"
    const val MODE_ALWAYS = "2"

    val blacklistUri: Uri
        get() = Settings.System.getUriFor(SHAKE_SENSORS_BLACKLIST_KEY)

    fun isEnabled(): Boolean =
        try {
            SystemProperties.getBoolean(DISABLE_SENSOR_PROP, false)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read $DISABLE_SENSOR_PROP", e)
            false
        }

    fun setEnabled(enabled: Boolean): Boolean =
        try {
            SystemProperties.set(DISABLE_SENSOR_PROP, enabled.toString())
            SystemProperties.getBoolean(DISABLE_SENSOR_PROP, !enabled) == enabled
        } catch (e: Exception) {
            Log.w(TAG, "Unable to update $DISABLE_SENSOR_PROP", e)
            false
        }

    fun loadAppConfigs(context: Context): Map<String, String> {
        val raw = try {
            Settings.System.getString(context.contentResolver, SHAKE_SENSORS_BLACKLIST_KEY) ?: ""
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read $SHAKE_SENSORS_BLACKLIST_KEY", e)
            ""
        }
        if (raw.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (entry in raw.split(';')) {
            val trimmed = entry.trim()
            if (trimmed.isEmpty()) continue
            val parts = trimmed.split(':', ',', limit = 2)
            val pkg = parts[0].trim()
            if (pkg.isEmpty()) continue
            val mode = parts.getOrNull(1)?.trim()
            val normalized = when (mode) {
                MODE_ALWAYS -> MODE_ALWAYS
                else -> MODE_FIRST_7_SECONDS
            }
            result[pkg] = normalized
        }
        return result
    }

    fun saveAppConfigs(context: Context, configMap: Map<String, String>): Boolean {
        val serialized = configMap.entries
            .asSequence()
            .filter { (pkg, mode) ->
                pkg.isNotBlank() && (mode == MODE_FIRST_7_SECONDS || mode == MODE_ALWAYS)
            }
            .joinToString(";") { (pkg, mode) -> "$pkg:$mode" }
        return try {
            Settings.System.putString(
                context.contentResolver,
                SHAKE_SENSORS_BLACKLIST_KEY,
                serialized,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Unable to save $SHAKE_SENSORS_BLACKLIST_KEY", e)
            false
        }
    }

    fun updateModeSelection(
        current: Map<String, String>,
        mode: String,
        selectedPackages: List<String>,
    ): Map<String, String> {
        val selectedSet = selectedPackages.toSet()
        val next = LinkedHashMap<String, String>()
        for ((pkg, existingMode) in current) {
            if (existingMode != mode && pkg !in selectedSet) {
                next[pkg] = existingMode
            }
        }
        for (pkg in selectedPackages.distinct()) {
            if (pkg.isNotBlank()) {
                next[pkg] = mode
            }
        }
        return next
    }
}
