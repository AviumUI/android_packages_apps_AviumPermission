/*
 * Copyright (C) 2026 The AviumUI Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.avium.permission.store

import android.content.Context
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings

/**
 * Reads user-configured quick-control precision levels for AviumPermission approval prompts.
 *
 * Configured from FeatureSettings -> System via Settings.Secure on the parent/owner user.
 */
object PermissionPromptControlConfig {
    const val SETTING_LAUNCH_PROMPT_LEVEL = "avium_permission_launch_prompt_level"
    const val SETTING_CLIPBOARD_PROMPT_LEVEL = "avium_permission_clipboard_prompt_level"

    const val LEVEL_MINIMAL = 0
    const val LEVEL_STANDARD = 1
    const val LEVEL_FULL = 2
    const val DEFAULT_LEVEL = LEVEL_STANDARD

    fun getLaunchPromptLevel(context: Context): Int =
        readLevel(context, SETTING_LAUNCH_PROMPT_LEVEL)

    fun getClipboardPromptLevel(context: Context): Int =
        readLevel(context, SETTING_CLIPBOARD_PROMPT_LEVEL)

    fun normalizeLevel(raw: Int): Int = when (raw) {
        LEVEL_MINIMAL, LEVEL_STANDARD, LEVEL_FULL -> raw
        else -> DEFAULT_LEVEL
    }

    private fun readLevel(context: Context, key: String): Int {
        val raw = try {
            val ownerUser = resolveOwnerUser(context)
            val resolver = if (ownerUser.identifier == UserHandle.myUserId()) {
                context.contentResolver
            } else {
                context.createContextAsUser(ownerUser, 0).contentResolver
            }
            Settings.Secure.getInt(resolver, key, DEFAULT_LEVEL)
        } catch (_: RuntimeException) {
            DEFAULT_LEVEL
        }
        return normalizeLevel(raw)
    }

    private fun resolveOwnerUser(context: Context): UserHandle {
        val myUser = UserHandle.of(UserHandle.myUserId())
        val userManager = context.getSystemService(UserManager::class.java) ?: return myUser
        return try {
            userManager.getProfileParent(myUser) ?: myUser
        } catch (_: RuntimeException) {
            myUser
        }
    }
}
