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
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.UserHandle
import org.avium.app.ClipboardAccessManager
import org.avium.permission.R
import java.util.concurrent.Executors

/**
 * Posts and cancels standard clipboard alert notifications when an app repeatedly
 * triggers unanswered clipboard permission prompts.
 *
 * Class name and broadcast actions are preserved for compatibility with
 * frameworks/base ClipboardAccessController.
 */
class ClipboardLiveNotificationReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val pkg = intent.getStringExtra(ClipboardAccessManager.EXTRA_PACKAGE_NAME)
            ?.takeIf { it.isNotBlank() } ?: return
        val userId = intent.getIntExtra(ClipboardAccessManager.EXTRA_USER_ID, UserHandle.myUserId())
        val op = intent.getIntExtra(ClipboardAccessManager.EXTRA_OP, 0)

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        worker.execute {
            try {
                when (action) {
                    ACTION_SHOW -> {
                        if (!ClipboardProfileHelper.isAccessibleUser(appContext, userId)) {
                            cancelAlertNotification(appContext, pkg, userId)
                            return@execute
                        }
                        if (op == ClipboardAccessManager.OP_READ ||
                            op == ClipboardAccessManager.OP_WRITE
                        ) {
                            showAlertNotification(appContext, pkg, userId, op)
                        }
                    }
                    ACTION_CANCEL -> cancelAlertNotification(appContext, pkg, userId)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun showAlertNotification(
        context: Context,
        packageName: String,
        userId: Int,
        op: Int,
    ) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(context, nm)

        val appLabel = resolveDisplayAppName(context, packageName, userId)
        val isRead = op == ClipboardAccessManager.OP_READ
        val title = context.getString(
            if (isRead) R.string.clipboard_notif_title_read
            else R.string.clipboard_notif_title_write,
            appLabel,
        )
        val body = context.getString(
            if (isRead) R.string.clipboard_notif_body_read
            else R.string.clipboard_notif_body_write,
            appLabel,
        )

        val logIntent = Intent(context, ClipboardLogActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(ClipboardLogActivity.EXTRA_FILTER_PACKAGE, packageName)
            putExtra(ClipboardLogActivity.EXTRA_FILTER_USER_ID, userId)
        }
        val contentPi = PendingIntent.getActivity(
            context,
            requestCode(packageName, userId, SLOT_CONTENT),
            logIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val viewLogsPi = PendingIntent.getActivity(
            context,
            requestCode(packageName, userId, SLOT_VIEW_LOGS),
            Intent(logIntent),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val managePermissionIntent = Intent(context, AppClipboardPermissionActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(ClipboardAccessManager.EXTRA_PACKAGE_NAME, packageName)
            putExtra(ClipboardAccessManager.EXTRA_USER_ID, userId)
        }
        val managePermissionPi = PendingIntent.getActivity(
            context,
            requestCode(packageName, userId, SLOT_MANAGE_PERMISSION),
            managePermissionIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val viewLogsAction = Notification.Action.Builder(
            null,
            context.getString(R.string.clipboard_notif_action_view_logs),
            viewLogsPi,
        )
            .setAuthenticationRequired(true)
            .build()

        val managePermissionAction = Notification.Action.Builder(
            null,
            context.getString(R.string.clipboard_notif_action_manage_permission),
            managePermissionPi,
        )
            .setAuthenticationRequired(true)
            .build()

        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_clipboard_24dp)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setOngoing(false)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setShowWhen(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(contentPi)
            .addAction(viewLogsAction)
            .addAction(managePermissionAction)
            .build()

        nm.notify(
            notificationTag(packageName, userId),
            notificationId(packageName, userId),
            notification,
        )
    }

    private fun ensureChannel(context: Context, nm: NotificationManager) {
        if (nm.getNotificationChannel(LEGACY_CHANNEL_ID) != null) {
            nm.deleteNotificationChannel(LEGACY_CHANNEL_ID)
        }
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.clipboard_notif_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.clipboard_notif_channel_desc)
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

    companion object {
        const val ACTION_SHOW = "org.avium.permission.action.SHOW_CLIPBOARD_LIVE_NOTIFICATION"
        const val ACTION_CANCEL = "org.avium.permission.action.CANCEL_CLIPBOARD_LIVE_NOTIFICATION"

        private const val CHANNEL_ID = "avium_clipboard_alerts"
        private const val LEGACY_CHANNEL_ID = "avium_clipboard_live_alerts"

        private const val SLOT_CONTENT = 0
        private const val SLOT_VIEW_LOGS = 1
        private const val SLOT_MANAGE_PERMISSION = 2

        private val worker = Executors.newSingleThreadExecutor()

        private fun notificationTag(packageName: String, userId: Int): String =
            "clip_alert:$userId:$packageName"

        private fun notificationId(packageName: String, userId: Int): Int =
            (packageName.hashCode() * 31 + userId) and 0x7fffffff

        private fun legacyNotificationTag(packageName: String, userId: Int, op: Int): String =
            "clip_live:$userId:$packageName:$op"

        private fun legacyNotificationId(packageName: String, userId: Int, op: Int): Int =
            ((packageName.hashCode() * 31 + userId) * 31 + op) and 0x7fffffff

        private fun requestCode(packageName: String, userId: Int, slot: Int): Int =
            ((packageName.hashCode() * 31 + userId) * 7 + slot) and 0x7fffffff

        fun cancelAlertNotification(
            context: Context,
            packageName: String,
            userId: Int,
        ) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.cancel(notificationTag(packageName, userId), notificationId(packageName, userId))
            nm.cancel(
                legacyNotificationTag(packageName, userId, ClipboardAccessManager.OP_READ),
                legacyNotificationId(packageName, userId, ClipboardAccessManager.OP_READ),
            )
            nm.cancel(
                legacyNotificationTag(packageName, userId, ClipboardAccessManager.OP_WRITE),
                legacyNotificationId(packageName, userId, ClipboardAccessManager.OP_WRITE),
            )
        }
    }
}
