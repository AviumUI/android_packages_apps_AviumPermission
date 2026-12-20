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

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class LaunchGrantProvider : ContentProvider() {
    private lateinit var database: GrantDatabase

    override fun onCreate(): Boolean {
        database = GrantDatabase(requireNotNull(context))
        return true
    }

    override fun getType(uri: Uri) = "application/json"
    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String>?,
    ) = 0

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val app = requireNotNull(context)
        val callerAppId = UserHandle.getAppId(Binder.getCallingUid())
        val ownAppId = UserHandle.getAppId(app.applicationInfo.uid)
        require(callerAppId == Process.SYSTEM_UID || callerAppId == ownAppId) {
            "Launch grants are only available to system_server and AviumPermission"
        }
        val db = database.writableDatabase
        return when (method) {
            "get" -> Bundle().apply {
                read(db, arg ?: "")?.let { putString("record", it) }
            }
            "list" -> Bundle().apply {
                putString("records", list(db).toString())
            }
            "save" -> {
                val success = save(db, extras?.getString("record"))
                if (success) onRulesMutated(app, db)
                Bundle().apply { putBoolean("success", success) }
            }
            "updateDecision" -> {
                val success = updateDecision(db, arg ?: "", extras?.getString("decision"))
                if (success) onRulesMutated(app, db)
                Bundle().apply { putBoolean("success", success) }
            }
            "revoke" -> {
                val success = revoke(db, arg ?: "")
                if (success) onRulesMutated(app, db)
                Bundle().apply { putBoolean("success", success) }
            }
            "revokeMany" -> {
                val keys = extras?.getStringArrayList("keys").orEmpty()
                val removed = revokeMany(db, keys)
                if (removed > 0) onRulesMutated(app, db)
                Bundle().apply {
                    putBoolean("success", removed > 0)
                    putInt("removed", removed)
                }
            }
            "clear" -> {
                val success = clear(app, db)
                if (success) onRulesMutated(app, db)
                Bundle().apply { putBoolean("success", success) }
            }
            "syncMirror" -> {
                val synced = syncMirror(app, db)
                Bundle().apply { putBoolean("success", synced) }
            }
            "logEvent" -> {
                val success = logEvent(app, db, extras)
                Bundle().apply { putBoolean("success", success) }
            }
            "listLogs" -> Bundle().apply {
                putString("logs", listLogs(db).toString())
            }
            "clearLogs" -> {
                val success = clearLogs(app, db)
                Bundle().apply { putBoolean("success", success) }
            }
            else -> Bundle()
        }
    }

    private fun onRulesMutated(app: Context, db: SQLiteDatabase) {
        syncMirror(app, db)
        app.contentResolver.notifyChange(PROVIDER_URI, null)
    }

    private fun read(db: SQLiteDatabase, key: String): String? {
        if (!LaunchGrantKey.isValidKey(key)) return null
        db.query(
            "grants",
            arrayOf("record"),
            "grant_key=?",
            arrayOf(key),
            null,
            null,
            null,
        ).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }

    private fun list(db: SQLiteDatabase): JSONArray {
        val records = JSONArray()
        db.query("grants", arrayOf("record"), null, null, null, null, "created_at DESC")
            .use { cursor ->
                while (cursor.moveToNext()) {
                    try {
                        val obj = JSONObject(cursor.getString(0))
                        if (!obj.has("decision")) {
                            obj.put("decision", LaunchGrantKey.DECISION_ALLOW)
                        }
                        records.put(obj)
                    } catch (_: JSONException) {
                    }
                }
            }
        return records
    }

    private fun save(db: SQLiteDatabase, encoded: String?): Boolean {
        if (encoded.isNullOrEmpty()) return false
        return try {
            val record = JSONObject(encoded)
            val key = record.getString("key")
            val rawDecision = record.optString("decision", LaunchGrantKey.DECISION_ALLOW)
            if (!LaunchGrantKey.isValidKey(key)
                || record.getInt("version") != LaunchGrantKey.RECORD_VERSION
                || record.getLong("createdAt") <= 0
                || !LaunchGrantKey.isValidDecision(rawDecision)
            ) {
                return false
            }
            record.put("decision", LaunchGrantKey.normalizeDecision(rawDecision))
            db.insertWithOnConflict(
                "grants",
                null,
                ContentValues().apply {
                    put("grant_key", key)
                    put("record", record.toString())
                    put("created_at", record.getLong("createdAt"))
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            ) != -1L
        } catch (_: JSONException) {
            false
        }
    }

    private fun updateDecision(db: SQLiteDatabase, key: String, decision: String?): Boolean {
        if (!LaunchGrantKey.isValidKey(key) || !LaunchGrantKey.isValidDecision(decision)) {
            return false
        }
        val normalized = LaunchGrantKey.normalizeDecision(decision)
        val existing = read(db, key) ?: return false
        return try {
            val record = JSONObject(existing)
            record.put("decision", normalized)
            db.update(
                "grants",
                ContentValues().apply {
                    put("record", record.toString())
                },
                "grant_key=?",
                arrayOf(key),
            ) > 0
        } catch (_: JSONException) {
            false
        }
    }

    private fun revoke(db: SQLiteDatabase, key: String): Boolean =
        LaunchGrantKey.isValidKey(key) &&
            db.delete("grants", "grant_key=?", arrayOf(key)) > 0

    private fun revokeMany(db: SQLiteDatabase, keys: List<String>): Int {
        val valid = keys.filter { LaunchGrantKey.isValidKey(it) }.distinct()
        if (valid.isEmpty()) return 0
        var removed = 0
        db.beginTransaction()
        try {
            valid.forEach { key ->
                removed += db.delete("grants", "grant_key=?", arrayOf(key))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return removed
    }

    private fun clear(app: Context, db: SQLiteDatabase): Boolean {
        return try {
            db.delete("grants", null, null)
            clearLegacySettings(app)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Unable to clear launch grants", e)
            false
        }
    }

    private fun clearLegacySettings(app: Context) {
        val identity = Binder.clearCallingIdentity()
        try {
            Settings.Secure.putStringForUser(
                app.contentResolver,
                LaunchGrantKey.SETTING_LEGACY_GRANTS,
                "[]",
                UserHandle.myUserId(),
            )
        } catch (e: Exception) {
            Log.w(TAG, "Unable to clear legacy launch grants setting", e)
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    private fun syncMirror(app: Context, db: SQLiteDatabase): Boolean {
        val mirror = JSONObject()
        db.query("grants", arrayOf("grant_key", "record"), null, null, null, null, null)
            .use { cursor ->
                while (cursor.moveToNext()) {
                    val key = cursor.getString(0)
                    if (!LaunchGrantKey.isValidKey(key)) continue
                    val decision = try {
                        LaunchGrantKey.normalizeDecision(
                            JSONObject(cursor.getString(1)).optString(
                                "decision",
                                LaunchGrantKey.DECISION_ALLOW,
                            )
                        )
                    } catch (_: JSONException) {
                        LaunchGrantKey.DECISION_ALLOW
                    }
                    mirror.put(key, decision)
                }
            }
        val identity = Binder.clearCallingIdentity()
        return try {
            Settings.Secure.putStringForUser(
                app.contentResolver,
                LaunchGrantKey.SETTING_RULES_MIRROR,
                mirror.toString(),
                UserHandle.myUserId(),
            )
        } catch (e: Exception) {
            Log.w(TAG, "Unable to sync launch rules mirror", e)
            false
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    private fun isLoggingEnabled(app: Context): Boolean {
        val identity = Binder.clearCallingIdentity()
        return try {
            Settings.Secure.getIntForUser(
                app.contentResolver,
                LaunchGrantKey.SETTING_LOGGING_ENABLED,
                1,
                UserHandle.myUserId(),
            ) != 0
        } catch (_: Exception) {
            true
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    private fun logEvent(app: Context, db: SQLiteDatabase, extras: Bundle?): Boolean {
        if (extras == null) return false
        if (!isLoggingEnabled(app)) return true
        val callerPkg = extras.getString("callerPackage").orEmpty()
        val targetPkg = extras.getString("targetPackage").orEmpty()
        if (callerPkg.isBlank() && targetPkg.isBlank()) return false
        val callerUser = extras.getInt("callerUserId", UserHandle.myUserId())
        val targetUser = extras.getInt("targetUserId", callerUser)
        val decision = extras.getString("decision").orEmpty()
        val source = extras.getString("source").orEmpty()
        val action = extras.getString("action").orEmpty()
        val rawTs = extras.getLong("timestamp", 0L)
        val timestamp = if (rawTs > 0L) rawTs else System.currentTimeMillis()
        return try {
            db.beginTransaction()
            try {
                db.insert(
                    "launch_logs",
                    null,
                    ContentValues().apply {
                        put("timestamp", timestamp)
                        put("caller_pkg", callerPkg)
                        put("caller_user", callerUser)
                        put("target_pkg", targetPkg)
                        put("target_user", targetUser)
                        put("decision", decision)
                        put("source", source)
                        put("action", action)
                    },
                )
                db.execSQL(
                    "DELETE FROM launch_logs WHERE id NOT IN (" +
                        "SELECT id FROM launch_logs ORDER BY timestamp DESC, id DESC LIMIT $MAX_LOG_ROWS)",
                )
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            val token = Binder.clearCallingIdentity()
            try {
                app.contentResolver.notifyChange(LOGS_URI, null)
            } finally {
                Binder.restoreCallingIdentity(token)
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Unable to log launch event", e)
            false
        }
    }

    private fun listLogs(db: SQLiteDatabase): JSONArray {
        val array = JSONArray()
        db.query(
            "launch_logs",
            arrayOf(
                "id",
                "timestamp",
                "caller_pkg",
                "caller_user",
                "target_pkg",
                "target_user",
                "decision",
                "source",
                "action",
            ),
            null,
            null,
            null,
            null,
            "timestamp DESC, id DESC",
            MAX_LOG_ROWS.toString(),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                array.put(
                    JSONObject().apply {
                        put("id", cursor.getLong(0))
                        put("timestamp", cursor.getLong(1))
                        put("callerPackage", cursor.getString(2))
                        put("callerUserId", cursor.getInt(3))
                        put("targetPackage", cursor.getString(4))
                        put("targetUserId", cursor.getInt(5))
                        put("decision", cursor.getString(6))
                        put("source", cursor.getString(7))
                        put("action", cursor.getString(8))
                    },
                )
            }
        }
        return array
    }

    private fun clearLogs(app: Context, db: SQLiteDatabase): Boolean {
        return try {
            db.delete("launch_logs", null, null)
            val token = Binder.clearCallingIdentity()
            try {
                app.contentResolver.notifyChange(LOGS_URI, null)
            } finally {
                Binder.restoreCallingIdentity(token)
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Unable to clear launch logs", e)
            false
        }
    }

    private inner class GrantDatabase(private val appContext: Context) : SQLiteOpenHelper(
        appContext,
        "launch_grants.db",
        null,
        2,
    ) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE grants (" +
                    "grant_key TEXT PRIMARY KEY NOT NULL, " +
                    "record TEXT NOT NULL, " +
                    "created_at INTEGER NOT NULL)"
            )
            createLaunchLogsTable(db)
            migrateSettingsGrants(db)
            syncMirror(appContext, db)
        }

        private fun createLaunchLogsTable(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS launch_logs (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "timestamp INTEGER NOT NULL, " +
                    "caller_pkg TEXT NOT NULL, " +
                    "caller_user INTEGER NOT NULL, " +
                    "target_pkg TEXT NOT NULL, " +
                    "target_user INTEGER NOT NULL, " +
                    "decision TEXT NOT NULL, " +
                    "source TEXT NOT NULL, " +
                    "action TEXT NOT NULL)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS idx_launch_logs_ts ON launch_logs(timestamp DESC)"
            )
        }

        override fun onOpen(db: SQLiteDatabase) {
            super.onOpen(db)
            val identity = Binder.clearCallingIdentity()
            val mirrorExists = try {
                Settings.Secure.getStringForUser(
                    appContext.contentResolver,
                    LaunchGrantKey.SETTING_RULES_MIRROR,
                    UserHandle.myUserId(),
                ) != null
            } catch (_: Exception) {
                true
            } finally {
                Binder.restoreCallingIdentity(identity)
            }
            if (!mirrorExists) {
                syncMirror(appContext, db)
            }
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                createLaunchLogsTable(db)
            }
        }

        private fun migrateSettingsGrants(db: SQLiteDatabase) {
            val identity = Binder.clearCallingIdentity()
            try {
                migrateSettingsGrantsLocked(db)
            } finally {
                Binder.restoreCallingIdentity(identity)
            }
        }

        private fun migrateSettingsGrantsLocked(db: SQLiteDatabase) {
            val app = appContext
            val resolver = app.contentResolver
            val userId = UserHandle.myUserId()
            val indexName = "avium_app_launch_grants_v2"
            val index = Settings.Secure.getStringForUser(resolver, indexName, userId)
                ?: return
            val migrated = ArrayList<String>()
            try {
                val keys = JSONArray(index)
                db.beginTransaction()
                for (i in 0 until keys.length()) {
                    val key = keys.optString(i)
                    if (!LaunchGrantKey.isValidKey(key)) continue
                    val setting = "avium_app_launch_grant_v2_$key"
                    val value = Settings.Secure.getStringForUser(resolver, setting, userId)
                        ?: continue
                    val record = JSONObject(value)
                    if (record.optInt("version") != LaunchGrantKey.RECORD_VERSION
                        || record.optString("key") != key
                        || record.optLong("createdAt") <= 0
                    ) continue
                    if (!record.has("decision")) {
                        record.put("decision", LaunchGrantKey.DECISION_ALLOW)
                    }
                    db.insertWithOnConflict(
                        "grants",
                        null,
                        ContentValues().apply {
                            put("grant_key", key)
                            put("record", record.toString())
                            put("created_at", record.getLong("createdAt"))
                        },
                        SQLiteDatabase.CONFLICT_REPLACE,
                    )
                    migrated.add(setting)
                }
                db.setTransactionSuccessful()
            } catch (_: Exception) {
                return
            } finally {
                if (db.inTransaction()) db.endTransaction()
            }
            // Delete source values only after the complete SQLite transaction succeeds.
            if (migrated.isNotEmpty()) {
                migrated.forEach { Settings.Secure.putStringForUser(resolver, it, null, userId) }
                Settings.Secure.putStringForUser(resolver, indexName, null, userId)
            }
        }
    }

    companion object {
        private const val TAG = "LaunchGrantProvider"
        private const val MAX_LOG_ROWS = 500
        val PROVIDER_URI: Uri = Uri.parse("content://org.avium.permission.launchgrants")
        val LOGS_URI: Uri = Uri.withAppendedPath(PROVIDER_URI, "logs")
    }
}
