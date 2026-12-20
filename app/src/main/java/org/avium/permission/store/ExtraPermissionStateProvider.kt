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
package org.avium.permission.store

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import org.avium.app.AppListAccessManager
import org.avium.app.ClipboardAccessManager
import org.avium.permission.R
import org.avium.permission.ui.clipboard.ClipboardProfileHelper

/**
 * Provides dynamic per-app and manager state for AviumPermission entries
 * dynamically registered into PermissionController via
 * `org.avium.permission.action.EXTRA_APP_PERMISSION` and
 * `org.avium.permission.action.EXTRA_PERMISSION_MANAGER`.
 */
class ExtraPermissionStateProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        if (!isTrustedCaller(ctx)) {
            throw SecurityException("Caller is not permitted to query extra permission state")
        }
        val token = Binder.clearCallingIdentity()
        return try {
            when (method) {
                METHOD_APP_STATE -> handleAppState(ctx, arg, extras)
                METHOD_MANAGER_STATE -> handleManagerState(ctx, arg)
                else -> null
            }
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun isTrustedCaller(context: Context): Boolean {
        val callingUid = Binder.getCallingUid()
        if (UserHandle.getAppId(callingUid) == Process.SYSTEM_UID ||
            callingUid == Process.myUid()
        ) {
            return true
        }
        return context.checkCallingPermission(Manifest.permission.GRANT_RUNTIME_PERMISSIONS) ==
            PackageManager.PERMISSION_GRANTED ||
            context.checkCallingPermission(Manifest.permission.INTERACT_ACROSS_USERS_FULL) ==
            PackageManager.PERMISSION_GRANTED ||
            context.checkCallingPermission(Manifest.permission.INTERACT_ACROSS_USERS) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun handleAppState(context: Context, key: String?, extras: Bundle?): Bundle? {
        if (key != KEY_CLIPBOARD_READ && key != KEY_CLIPBOARD_WRITE && key != KEY_CLIPBOARD_APP) {
            return null
        }
        val pkg = extras?.getString(EXTRA_TARGET_PACKAGE)
        if (pkg.isNullOrBlank()) {
            return Bundle().apply { putBoolean(KEY_VISIBLE, false) }
        }
        val userId = extras.getInt(EXTRA_TARGET_USER_ID, UserHandle.myUserId())
        if (!ClipboardProfileHelper.isAccessibleUser(context, userId)) {
            return Bundle().apply { putBoolean(KEY_VISIBLE, false) }
        }
        val manager = context.getSystemService(ClipboardAccessManager::class.java)
            ?: return Bundle().apply { putBoolean(KEY_VISIBLE, false) }

        val appInfo = try {
            val userContext = context.createContextAsUser(UserHandle.of(userId), 0)
            userContext.packageManager.getApplicationInfo(pkg, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return Bundle().apply { putBoolean(KEY_VISIBLE, false) }
        } catch (_: RuntimeException) {
            return Bundle().apply { putBoolean(KEY_VISIBLE, false) }
        }

        val exempt = try {
            manager.isCoreExemptPackage(pkg, userId)
        } catch (_: RuntimeException) {
            true
        }
        if (exempt) {
            return Bundle().apply { putBoolean(KEY_VISIBLE, false) }
        }

        val isSys = (appInfo.flags and
            (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
        val sysManaged = isSys && try {
            manager.isSystemAppManaged(pkg, userId)
        } catch (_: RuntimeException) {
            false
        }

        if (isSys && !sysManaged) {
            return Bundle().apply {
                putBoolean(KEY_VISIBLE, true)
                putBoolean(KEY_ALLOWED, true)
                putString(KEY_SUMMARY, context.getString(R.string.clipboard_system_default_allowed))
            }
        }

        if (key == KEY_CLIPBOARD_READ || key == KEY_CLIPBOARD_WRITE) {
            val op = if (key == KEY_CLIPBOARD_READ) {
                ClipboardAccessManager.OP_READ
            } else {
                ClipboardAccessManager.OP_WRITE
            }
            val mode = try {
                manager.getPolicy(pkg, op, userId)
            } catch (_: RuntimeException) {
                ClipboardAccessManager.MODE_ASK
            }
            return Bundle().apply {
                putBoolean(KEY_VISIBLE, true)
                putBoolean(KEY_ALLOWED, isAllowedMode(mode))
                putString(KEY_SUMMARY, policyLabel(context, mode))
            }
        }

        val readMode = try {
            manager.getPolicy(pkg, ClipboardAccessManager.OP_READ, userId)
        } catch (_: RuntimeException) {
            ClipboardAccessManager.MODE_ASK
        }
        val writeMode = try {
            manager.getPolicy(pkg, ClipboardAccessManager.OP_WRITE, userId)
        } catch (_: RuntimeException) {
            ClipboardAccessManager.MODE_ASK
        }
        val allowed = isAllowedMode(readMode) || isAllowedMode(writeMode)
        val summary = context.getString(
            R.string.clipboard_app_summary_format,
            policyLabel(context, readMode),
            policyLabel(context, writeMode),
        )
        return Bundle().apply {
            putBoolean(KEY_VISIBLE, true)
            putBoolean(KEY_ALLOWED, allowed)
            putString(KEY_SUMMARY, summary)
        }
    }

    private fun handleManagerState(context: Context, key: String?): Bundle? = when (key) {
        KEY_CLIPBOARD_MANAGER -> Bundle().apply {
            putBoolean(KEY_VISIBLE, true)
            putString(KEY_SUMMARY, context.getString(R.string.clipboard_summary))
        }
        KEY_APP_LIST_MANAGER -> {
            val manager = context.getSystemService(AppListAccessManager::class.java)
            val enabled = try {
                manager?.isEnabled() ?: true
            } catch (_: RuntimeException) {
                true
            }
            Bundle().apply {
                putBoolean(KEY_VISIBLE, true)
                putString(
                    KEY_SUMMARY,
                    context.getString(
                        if (enabled) R.string.app_list_summary else R.string.app_list_summary_disabled,
                    ),
                )
            }
        }
        else -> null
    }

    private fun isAllowedMode(mode: Int): Boolean =
        mode == ClipboardAccessManager.MODE_ALLOW_ALWAYS ||
            mode == ClipboardAccessManager.MODE_ALLOW_FOREGROUND ||
            mode == ClipboardAccessManager.MODE_ALLOW_TEMPORARY

    private fun policyLabel(context: Context, mode: Int): String = context.getString(
        when (mode) {
            ClipboardAccessManager.MODE_ALLOW_ALWAYS -> R.string.clipboard_policy_allow_always
            ClipboardAccessManager.MODE_ALLOW_FOREGROUND ->
                R.string.clipboard_policy_allow_foreground
            ClipboardAccessManager.MODE_ALLOW_TEMPORARY ->
                R.string.clipboard_policy_allow_temporary
            ClipboardAccessManager.MODE_DENY_ALWAYS -> R.string.clipboard_policy_deny_always
            else -> R.string.clipboard_policy_ask
        },
    )

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        const val AUTHORITY = "org.avium.permission.extra_state"
        private const val METHOD_APP_STATE = "getAppPermissionState"
        private const val METHOD_MANAGER_STATE = "getManagerPermissionState"
        private const val EXTRA_TARGET_PACKAGE = "org.avium.permission.extra.PACKAGE_NAME"
        private const val EXTRA_TARGET_USER_ID = "org.avium.permission.extra.USER_ID"
        private const val KEY_VISIBLE = "visible"
        private const val KEY_ALLOWED = "allowed"
        private const val KEY_SUMMARY = "summary"
        private const val KEY_CLIPBOARD_APP = "avium_clipboard_permission"
        private const val KEY_CLIPBOARD_READ = "avium_clipboard_read"
        private const val KEY_CLIPBOARD_WRITE = "avium_clipboard_write"
        private const val KEY_CLIPBOARD_MANAGER = "avium_clipboard_manager"
        private const val KEY_APP_LIST_MANAGER = "avium_app_list_manager"
    }
}
