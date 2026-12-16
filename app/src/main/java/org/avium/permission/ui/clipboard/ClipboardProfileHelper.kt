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

import android.content.Context
import android.content.pm.UserInfo
import android.os.UserHandle
import android.os.UserManager
import org.avium.permission.R

internal data class ClipboardManagedProfile(
    val userId: Int,
    val userHandle: UserHandle,
    val spaceLabel: String?,
    val isClone: Boolean,
    val isPrivate: Boolean,
    val isWork: Boolean,
)

internal object ClipboardProfileHelper {

    fun ownerUserId(context: Context): Int {
        val myUserId = UserHandle.myUserId()
        val um = context.getSystemService(UserManager::class.java) ?: return myUserId
        return try {
            um.getProfileParent(UserHandle.of(myUserId))?.identifier ?: myUserId
        } catch (_: RuntimeException) {
            myUserId
        }
    }

    fun isAccessibleUser(context: Context, targetUserId: Int): Boolean {
        val myUserId = UserHandle.myUserId()
        if (targetUserId == myUserId) return true
        if (targetUserId < 0) return false
        val um = context.getSystemService(UserManager::class.java) ?: return false
        val owner = ownerUserId(context)
        val inProfileGroup = try {
            um.getProfiles(owner).any { it.id == targetUserId }
        } catch (_: RuntimeException) {
            false
        }
        if (!inProfileGroup) return false
        return try {
            val handle = UserHandle.of(targetUserId)
            um.isUserUnlocked(targetUserId) && !um.isQuietModeEnabled(handle)
        } catch (_: RuntimeException) {
            false
        }
    }

    fun activeProfiles(context: Context): List<ClipboardManagedProfile> {
        val owner = ownerUserId(context)
        val um = context.getSystemService(UserManager::class.java)
            ?: return listOf(
                ClipboardManagedProfile(
                    userId = owner,
                    userHandle = UserHandle.of(owner),
                    spaceLabel = null,
                    isClone = false,
                    isPrivate = false,
                    isWork = false,
                ),
            )

        val profiles: List<UserInfo> = try {
            um.getProfiles(owner)
        } catch (_: RuntimeException) {
            emptyList()
        }
        val result = ArrayList<ClipboardManagedProfile>()
        for (profile in profiles) {
            val isOwner = profile.id == owner
            val isClone = profile.isCloneProfile
            val isPrivate = profile.isPrivateProfile
            val isWork = profile.isManagedProfile
            if (!isOwner && !isClone && !isPrivate && !isWork) {
                continue
            }
            val handle = UserHandle.of(profile.id)
            if (!isOwner) {
                val accessible = try {
                    um.isUserUnlocked(profile.id) && !um.isQuietModeEnabled(handle)
                } catch (_: RuntimeException) {
                    false
                }
                if (!accessible) {
                    continue
                }
            }
            val spaceLabel = when {
                isClone -> context.getString(R.string.profile_clone)
                isPrivate -> context.getString(R.string.profile_private)
                isWork -> context.getString(R.string.profile_work)
                else -> null
            }
            result.add(
                ClipboardManagedProfile(
                    userId = profile.id,
                    userHandle = handle,
                    spaceLabel = spaceLabel,
                    isClone = isClone,
                    isPrivate = isPrivate,
                    isWork = isWork,
                ),
            )
        }
        if (result.isEmpty()) {
            result.add(
                ClipboardManagedProfile(
                    userId = owner,
                    userHandle = UserHandle.of(owner),
                    spaceLabel = null,
                    isClone = false,
                    isPrivate = false,
                    isWork = false,
                ),
            )
        } else {
            result.sortBy {
                when {
                    it.userId == owner -> 0
                    it.isWork -> 1
                    it.isClone -> 2
                    it.isPrivate -> 3
                    else -> 4
                }
            }
        }
        return result
    }

    fun resolveSpaceLabel(context: Context, userId: Int): String? {
        val um = context.getSystemService(UserManager::class.java) ?: return null
        val info: UserInfo = try {
            um.getUserInfo(userId)
        } catch (_: RuntimeException) {
            null
        } ?: return null
        return when {
            info.isCloneProfile -> context.getString(R.string.profile_clone)
            info.isPrivateProfile -> context.getString(R.string.profile_private)
            info.isManagedProfile -> context.getString(R.string.profile_work)
            else -> null
        }
    }

    fun appKey(userId: Int, packageName: String): String = "$userId:$packageName"
}
