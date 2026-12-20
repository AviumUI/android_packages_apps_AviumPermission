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
import android.content.pm.PackageManager
import android.os.UserHandle
import android.os.UserManager
import android.util.PackageUtils
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/**
 * Shared v2 launch rule schema and signer-bound key derivation.
 *
 * The canonical identity string and SHA-256 hashing MUST stay byte-for-byte identical
 * to ActivityStartInterceptor in frameworks/base.
 */
object LaunchGrantKey {
    const val RECORD_VERSION = 2
    const val DECISION_ALLOW = "allow"
    const val DECISION_DENY = "deny"

    const val SETTING_INTERCEPTION_ENABLED = "avium_app_launch_interception_enabled"
    const val SETTING_LOGGING_ENABLED = "avium_app_launch_logging_enabled"
    const val SETTING_RULES_MIRROR = "avium_app_launch_rules_v2"
    const val SETTING_LEGACY_GRANTS = "avium_app_launch_grants"

    val VALID_KEY_REGEX = Regex("[a-fA-F0-9]{64}")

    fun isValidKey(key: String?): Boolean = !key.isNullOrEmpty() && VALID_KEY_REGEX.matches(key)

    fun normalizeDecision(raw: String?): String =
        if (DECISION_DENY == raw) DECISION_DENY else DECISION_ALLOW

    fun isValidDecision(raw: String?): Boolean =
        raw.isNullOrEmpty() || raw == DECISION_ALLOW || raw == DECISION_DENY

    fun buildAnyScope(): JSONObject = JSONObject().apply {
        put("any", true)
        put("scheme", "")
        put("host", "")
        put("port", -1)
        put("action", "")
        put("selectorAction", "")
        put("mimeType", "")
        put("component", "")
    }

    fun canonicalScope(scope: JSONObject): String {
        if (scope.optBoolean("any", false)) {
            return "any"
        }
        val scheme = scope.optString("scheme", "").lowercase()
        val action = scope.optString("action", "")
        val selectorAction = scope.optString("selectorAction", "")
        val mimeType = scope.optString("mimeType", "")
        return if (scheme.isNotEmpty()) {
            val host = scope.optString("host", "").lowercase()
            val port = scope.optInt("port", -1)
            "link|$scheme|$host|$port|$action|$selectorAction|$mimeType"
        } else {
            val component = scope.optString("component", "")
            "activity|$component|$action|$selectorAction|$mimeType"
        }
    }

    fun computeKey(
        sourceSerial: Long,
        sourcePackage: String,
        sourceSignerDigest: String,
        targetSerial: Long,
        targetPackage: String,
        targetSignerDigest: String,
        scope: JSONObject,
    ): String {
        val identity = "$sourceSerial:$sourcePackage:$sourceSignerDigest" +
            ":$targetSerial:$targetPackage:$targetSignerDigest" +
            ":${canonicalScope(scope)}"
        return requireNotNull(
            PackageUtils.computeSha256Digest(identity.toByteArray(StandardCharsets.UTF_8)),
        )
    }

    fun buildAppPairRecord(
        context: Context,
        sourcePackage: String,
        sourceUser: Int,
        targetPackage: String,
        targetUser: Int,
        decision: String,
    ): JSONObject? {
        val normalizedDecision = normalizeDecision(decision)
        val users = context.getSystemService(UserManager::class.java) ?: return null
        val sourceSerial = users.getSerialNumberForUser(UserHandle.of(sourceUser))
        val targetSerial = users.getSerialNumberForUser(UserHandle.of(targetUser))
        if (sourceSerial < 0 || targetSerial < 0) return null

        val sourceSigner = computePackageSignerDigest(context, sourcePackage, sourceUser)
            ?: return null
        val targetSigner = computePackageSignerDigest(context, targetPackage, targetUser)
            ?: return null

        val scope = buildAnyScope()
        val key = computeKey(
            sourceSerial = sourceSerial,
            sourcePackage = sourcePackage,
            sourceSignerDigest = sourceSigner,
            targetSerial = targetSerial,
            targetPackage = targetPackage,
            targetSignerDigest = targetSigner,
            scope = scope,
        )
        return JSONObject().apply {
            put("version", RECORD_VERSION)
            put("key", key)
            put("decision", normalizedDecision)
            put("createdAt", System.currentTimeMillis())
            put("sourcePackage", sourcePackage)
            put("sourceUser", sourceUser)
            put("sourceSerial", sourceSerial)
            put("targetPackage", targetPackage)
            put("targetUser", targetUser)
            put("targetSerial", targetSerial)
            put("scope", scope)
        }
    }

    private fun computePackageSignerDigest(
        context: Context,
        packageName: String,
        userId: Int,
    ): String? {
        return try {
            val pm = context.createContextAsUser(UserHandle.of(userId), 0).packageManager
            val info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val signers = info.signingInfo?.apkContentsSigners
            if (signers.isNullOrEmpty()) return null
            PackageUtils.computeSignaturesSha256Digest(signers)
        } catch (_: Exception) {
            null
        }
    }
}
