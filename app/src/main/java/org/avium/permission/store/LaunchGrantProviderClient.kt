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

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.UserHandle
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

object LaunchGrantProviderClient {
    val uri: Uri = LaunchGrantProvider.PROVIDER_URI

    fun get(context: Context, userId: Int, key: String): JSONObject? = try {
        val raw = context.createContextAsUser(UserHandle.of(userId), 0)
            .contentResolver.call(uri, "get", key, null)
            ?.getString("record")
        if (raw.isNullOrEmpty()) null else JSONObject(raw)
    } catch (_: Exception) {
        null
    }

    fun list(context: Context, userId: Int): List<JSONObject> = try {
        val result = context.createContextAsUser(UserHandle.of(userId), 0)
            .contentResolver.call(uri, "list", null, null)
        val records = JSONArray(result?.getString("records") ?: "[]")
        (0 until records.length()).map { records.getJSONObject(it) }
    } catch (_: Exception) {
        emptyList()
    }

    fun save(context: Context, userId: Int, record: JSONObject): Boolean = try {
        val extras = Bundle().apply { putString("record", record.toString()) }
        context.createContextAsUser(UserHandle.of(userId), 0)
            .contentResolver.call(uri, "save", null, extras)
            ?.getBoolean("success") == true
    } catch (_: Exception) {
        false
    }

    fun updateDecision(context: Context, userId: Int, key: String, decision: String): Boolean = try {
        val extras = Bundle().apply { putString("decision", decision) }
        context.createContextAsUser(UserHandle.of(userId), 0)
            .contentResolver.call(uri, "updateDecision", key, extras)
            ?.getBoolean("success") == true
    } catch (_: Exception) {
        false
    }

    fun revoke(context: Context, userId: Int, key: String): Boolean = try {
        context.createContextAsUser(UserHandle.of(userId), 0).contentResolver
            .call(uri, "revoke", key, null)?.getBoolean("success") == true
    } catch (_: Exception) {
        false
    }

    fun revokeMany(context: Context, userId: Int, keys: List<String>): Boolean = try {
        val extras = Bundle().apply { putStringArrayList("keys", ArrayList(keys)) }
        context.createContextAsUser(UserHandle.of(userId), 0).contentResolver
            .call(uri, "revokeMany", null, extras)?.getBoolean("success") == true
    } catch (_: Exception) {
        false
    }

    fun clear(context: Context, userId: Int): Boolean = try {
        context.createContextAsUser(UserHandle.of(userId), 0).contentResolver
            .call(uri, "clear", null, null)?.getBoolean("success") == true
    } catch (_: Exception) {
        false
    }

    fun isInterceptionEnabled(context: Context, userId: Int): Boolean = try {
        Settings.Secure.getIntForUser(
            context.contentResolver,
            LaunchGrantKey.SETTING_INTERCEPTION_ENABLED,
            1,
            userId,
        ) != 0
    } catch (_: Exception) {
        true
    }

    fun setInterceptionEnabled(context: Context, userId: Int, enabled: Boolean): Boolean = try {
        Settings.Secure.putIntForUser(
            context.contentResolver,
            LaunchGrantKey.SETTING_INTERCEPTION_ENABLED,
            if (enabled) 1 else 0,
            userId,
        )
    } catch (_: Exception) {
        false
    }
}
