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
package org.avium.permission.ui.approval

import android.content.Context
import android.content.Intent
import org.avium.permission.R
import org.json.JSONObject

/** Shared by the approval explanation and the management screen. */
object LaunchGrantText {
    fun scope(context: Context, scope: JSONObject): String {
        if (scope.optBoolean("any", false)) {
            return context.getString(R.string.launch_grants_any_scope)
        }
        val scheme = scope.optString("scheme")
        val host = scope.optString("host")
        val port = scope.optInt("port", -1)
        val address = if (host.isEmpty()) "$scheme:"
            else "$scheme://$host" + if (port == -1) "" else ":$port"
        val route = if (scheme.isEmpty()) context.getString(R.string.launch_grants_activity)
            else context.getString(R.string.launch_grants_link, address)
        val action = when (val value = scope.optString("action")) {
            Intent.ACTION_VIEW -> context.getString(R.string.launch_grants_view)
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE ->
                context.getString(R.string.launch_grants_share)
            Intent.ACTION_MAIN -> context.getString(R.string.launch_grants_open)
            else -> value
        }
        return listOf(route, action, scope.optString("mimeType"))
            .filter { it.isNotEmpty() }.distinct().joinToString(" · ")
    }
}
