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

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.widget.Toast
import org.avium.app.ClipboardAccessManager
import org.avium.permission.R
import java.util.concurrent.Executors

/**
 * Posts and handles Android 16 promoted ongoing (Live Update) notifications when an app
 * repeatedly triggers clipboard permission prompts without the user selecting an option.
 */
class ClipboardLiveNotificationReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val pkg = intent.getStringExtra(ClipboardAccessManager.EXTRA_PACKAGE_NAME)
            ?.takeIf { it.isNotBlank() } ?: return
        val userId = intent.getIntExtra(ClipboardAccessManager.EXTRA_USER_ID, UserHandle.myUserId())
        val op = intent.getIntExtra(ClipboardAccessManager.EXTRA_OP, 0)
        if (op != ClipboardAccessManager.OP_READ && op != ClipboardAccessManager.OP_WRITE) {
            return
        }
        val tempMinutes = intent.getIntExtra(
            ClipboardAccessManager.EXTRA_TEMP_MINUTES,
            ClipboardAccessManager.DEFAULT_TEMP_DURATION_MINUTES,
        ).coerceIn(
            ClipboardAccessManager.MIN_TEMP_DURATION_MINUTES,
            ClipboardAccessManager.MAX_TEMP_DURATION_MINUTES,
        )

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        worker.execute {
            try {
                if (action == ACTION_CANCEL || action == ACTION_KEEP_DENIED) {
                    cancelLiveNotification(appContext, pkg, userId, op)
                    return@execute
                }
                if (!ClipboardProfileHelper.isAccessibleUser(appContext, userId)) {
                    cancelLiveNotification(appContext, pkg, userId, op)
                    return@execute
                }
                when (action) {
                    ACTION_SHOW -> showLiveNotification(appContext, pkg, userId, op, tempMinutes)
                    ACTION_ALLOW_FOREGROUND -> applyQuickPolicy(
                        appContext,
                        pkg,
                        userId,
                        op,
                        ClipboardAccessManager.MODE_ALLOW_FOREGROUND,
                        0L,
                    )
                    ACTION_ALLOW_TEMPORARY -> applyQuickPolicy(
                        appContext,
                        pkg,
                        userId,
                        op,
                        ClipboardAccessManager.MODE_ALLOW_TEMPORARY,
                        tempMinutes.toLong(),
                    )
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun showLiveNotification(
        context: Context,
        packageName: String,
        userId: Int,
        op: Int,
        tempMinutes: Int,
    ) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(context, nm)

        val appLabel = resolveDisplayAppName(context, packageName, userId)
        val isRead = op == ClipboardAccessManager.OP_READ
        val title = context.getString(
            if (isRead) R.string.clipboard_live_notif_title_read
            else R.string.clipboard_live_notif_title_write,
        )
        val chipText = context.getString(
            if (isRead) R.string.clipboard_live_notif_chip_read
            else R.string.clipboard_live_notif_chip_write,
        )
        val body = context.getString(
            if (isRead) R.string.clipboard_live_notif_body_read
            else R.string.clipboard_live_notif_body_write,
            appLabel,
        )

        val aliasClass = if (isRead) {
            "org.avium.permission.ui.clipboard.AppClipboardReadPermissionAlias"
        } else {
            "org.avium.permission.ui.clipboard.AppClipboardWritePermissionAlias"
        }
        val contentIntent = Intent().apply {
            component = ComponentName(context.packageName, aliasClass)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(ClipboardAccessManager.EXTRA_PACKAGE_NAME, packageName)
            putExtra(ClipboardAccessManager.EXTRA_USER_ID, userId)
            putExtra(ClipboardAccessManager.EXTRA_OP, op)
        }
        val contentPi = PendingIntent.getActivity(
            context,
            requestCode(packageName, userId, op, 0),
            contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val keepDeniedAction = Notification.Action.Builder(
            null,
            context.getString(R.string.clipboard_live_action_keep_denied),
            buildActionPendingIntent(context, ACTION_KEEP_DENIED, packageName, userId, op, tempMinutes, 1),
        )
            .setAuthenticationRequired(true)
            .build()

        val allowForegroundAction = Notification.Action.Builder(
            null,
            context.getString(R.string.clipboard_live_action_allow_foreground),
            buildActionPendingIntent(context, ACTION_ALLOW_FOREGROUND, packageName, userId, op, tempMinutes, 2),
        )
            .setAuthenticationRequired(true)
            .build()

        val allowTemporaryAction = Notification.Action.Builder(
            null,
            context.getString(R.string.clipboard_live_action_allow_temporary),
            buildActionPendingIntent(context, ACTION_ALLOW_TEMPORARY, packageName, userId, op, tempMinutes, 3),
        )
            .setAuthenticationRequired(true)
            .build()

        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_clipboard_24dp)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setShortCriticalText(chipText)
            .setOngoing(true)
            .setRequestPromotedOngoing(true)
            .setAutoCancel(false)
            .setShowWhen(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setTimeoutAfter(LIVE_NOTIFICATION_TIMEOUT_MS)
            .setContentIntent(contentPi)
            .addAction(keepDeniedAction)
            .addAction(allowForegroundAction)
            .addAction(allowTemporaryAction)
            .build()

        nm.notify(notificationTag(packageName, userId, op), notificationId(packageName, userId, op), notification)
    }

    private fun cancelLiveNotification(
        context: Context,
        packageName: String,
        userId: Int,
        op: Int,
    ) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.cancel(notificationTag(packageName, userId, op), notificationId(packageName, userId, op))
    }

    private fun applyQuickPolicy(
        context: Context,
        packageName: String,
        userId: Int,
        op: Int,
        mode: Int,
        durationMinutes: Long,
    ) {
        val manager = context.getSystemService(ClipboardAccessManager::class.java)
        val resolvedDuration = if (mode == ClipboardAccessManager.MODE_ALLOW_TEMPORARY) {
            val fromMgr = try {
                manager?.getTemporaryDurationMinutes(userId)
            } catch (_: RuntimeException) {
                null
            }
            (fromMgr?.toLong() ?: durationMinutes).coerceIn(
                ClipboardAccessManager.MIN_TEMP_DURATION_MINUTES.toLong(),
                ClipboardAccessManager.MAX_TEMP_DURATION_MINUTES.toLong(),
            )
        } else {
            0L
        }
        val saved = try {
            manager?.setPolicy(packageName, op, mode, resolvedDuration, userId) == true
        } catch (_: RuntimeException) {
            false
        }
        cancelLiveNotification(context, packageName, userId, op)

        val appLabel = resolveDisplayAppName(context, packageName, userId)
        val isRead = op == ClipboardAccessManager.OP_READ
        val toastText = if (!saved) {
            context.getString(R.string.clipboard_save_failed)
        } else if (mode == ClipboardAccessManager.MODE_ALLOW_FOREGROUND) {
            context.getString(
                if (isRead) R.string.clipboard_live_applied_foreground_read
                else R.string.clipboard_live_applied_foreground_write,
                appLabel,
            )
        } else {
            context.getString(
                if (isRead) R.string.clipboard_live_applied_temp_read
                else R.string.clipboard_live_applied_temp_write,
                appLabel,
                resolvedDuration.toInt(),
            )
        }
        mainHandler.post {
            Toast.makeText(context, toastText, Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildActionPendingIntent(
        context: Context,
        action: String,
        packageName: String,
        userId: Int,
        op: Int,
        tempMinutes: Int,
        slot: Int,
    ): PendingIntent {
        val intent = Intent(action).apply {
            component = ComponentName(context, ClipboardLiveNotificationReceiver::class.java)
            putExtra(ClipboardAccessManager.EXTRA_PACKAGE_NAME, packageName)
            putExtra(ClipboardAccessManager.EXTRA_USER_ID, userId)
            putExtra(ClipboardAccessManager.EXTRA_OP, op)
            putExtra(ClipboardAccessManager.EXTRA_TEMP_MINUTES, tempMinutes)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode(packageName, userId, op, slot),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureChannel(context: Context, nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.clipboard_live_notif_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.clipboard_live_notif_channel_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun resolveDisplayAppName(
        context: Context,
        packageName: String,
        userId: Int,
    ): String {
        val label = try {
            val userContext = context.createContextAsUser(UserHandle.of(userId), 0)
            val pm = userContext.packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString().ifBlank { packageName }
        } catch (_: PackageManager.NameNotFoundException) {
            packageName
        } catch (_: RuntimeException) {
            packageName
        }
        val space = ClipboardProfileHelper.resolveSpaceLabel(context, userId)
        return if (space != null) "$label ($space)" else label
    }

    private fun notificationTag(packageName: String, userId: Int, op: Int): String =
        "clip_live:$userId:$packageName:$op"

    private fun notificationId(packageName: String, userId: Int, op: Int): Int =
        ((packageName.hashCode() * 31 + userId) * 31 + op) and 0x7fffffff

    private fun requestCode(packageName: String, userId: Int, op: Int, slot: Int): Int =
        (((packageName.hashCode() * 31 + userId) * 31 + op) * 7 + slot) and 0x7fffffff

    companion object {
        const val ACTION_SHOW = "org.avium.permission.action.SHOW_CLIPBOARD_LIVE_NOTIFICATION"
        const val ACTION_CANCEL = "org.avium.permission.action.CANCEL_CLIPBOARD_LIVE_NOTIFICATION"
        private const val ACTION_KEEP_DENIED =
            "org.avium.permission.action.LIVE_NOTIF_KEEP_DENIED"
        private const val ACTION_ALLOW_FOREGROUND =
            "org.avium.permission.action.LIVE_NOTIF_ALLOW_FOREGROUND"
        private const val ACTION_ALLOW_TEMPORARY =
            "org.avium.permission.action.LIVE_NOTIF_ALLOW_TEMPORARY"

        private const val CHANNEL_ID = "avium_clipboard_live_alerts"
        private const val LIVE_NOTIFICATION_TIMEOUT_MS = 10 * 60_000L

        private val worker = Executors.newSingleThreadExecutor()
        private val mainHandler = Handler(Looper.getMainLooper())
    }
}
