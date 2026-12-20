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

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.avium.app.ClipboardAccessManager
import org.avium.permission.R
import org.avium.permission.ui.compose.AviumPermissionTheme
import org.avium.permission.ui.compose.DrawableImage
import org.avium.permission.ui.compose.PermissionSettingsScaffold
import org.avium.permission.ui.compose.SettingsCardGroup
import org.avium.permission.ui.compose.SettingsCardPosition
import org.avium.permission.ui.compose.SettingsChevronIcon
import org.avium.permission.ui.compose.SettingsLoadingIndicator
import org.avium.permission.ui.compose.SettingsPreferenceItem
import org.avium.permission.ui.compose.SettingsSectionHeader
import org.avium.permission.ui.compose.SettingsSwitchItem
import org.avium.permission.ui.compose.cardPositionFor
import org.avium.provider.SettingsExt
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Per-app clipboard permission screen modeled after AOSP Android 16's
 * App Info -> Permissions -> <Permission> (Material 3 Expressive).
 */
class AppClipboardPermissionActivity : ComponentActivity() {

    private data class AppPermissionState(
        val packageName: String,
        val userId: Int,
        val spaceLabel: String?,
        val label: String,
        val icon: Drawable?,
        val isSystemApp: Boolean,
        val isManaged: Boolean,
        val readMode: Int,
        val readExpiryMs: Long,
        val writeMode: Int,
        val writeExpiryMs: Long,
        val tempDurationMinutes: Int,
    )

    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var generation = 0
    private var resumed = false

    private var targetPackage: String = ""
    private var targetUserId: Int = UserHandle.myUserId()
    private var targetOp by mutableStateOf(OP_BOTH)
    private var observedResolver: ContentResolver? = null
    private var loading by mutableStateOf(false)
    private var uiState by mutableStateOf<AppPermissionState?>(null)

    private val settingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (resumed) refresh()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addSystemFlags(WindowManager.LayoutParams.SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS)

        if (!parseTargetFromIntent(intent)) {
            finish()
            return
        }
        title = getString(titleResForOp(targetOp))

        setContent {
            AviumPermissionTheme {
                AppClipboardPermissionScreen(
                    loading = loading,
                    state = uiState,
                    targetOp = targetOp,
                    onBack = { finish() },
                    onToggleSystemManaged = { managed -> setSystemAppManaged(managed) },
                    onSelectPolicy = { op, mode, refreshedTemp -> setPolicy(op, mode, refreshedTemp) },
                    onOpenAllApps = {
                        startActivity(Intent(this, ClipboardManagementActivity::class.java))
                    },
                    onOpenLogs = {
                        startActivity(
                            Intent(this, ClipboardLogActivity::class.java).apply {
                                if (targetPackage.isNotBlank()) {
                                    putExtra(ClipboardLogActivity.EXTRA_FILTER_PACKAGE, targetPackage)
                                    putExtra(ClipboardLogActivity.EXTRA_FILTER_USER_ID, targetUserId)
                                }
                            },
                        )
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!parseTargetFromIntent(intent)) {
            finish()
            return
        }
        setIntent(intent)
        title = getString(titleResForOp(targetOp))
        if (resumed) {
            registerSettingsObserver()
            refresh()
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        registerSettingsObserver()
        refresh()
    }

    override fun onPause() {
        resumed = false
        generation++
        unregisterSettingsObserver()
        super.onPause()
    }

    private fun registerSettingsObserver() {
        unregisterSettingsObserver()
        val resolver = try {
            if (targetUserId != UserHandle.myUserId()) {
                createContextAsUser(UserHandle.of(targetUserId), 0).contentResolver
            } else {
                contentResolver
            }
        } catch (_: RuntimeException) {
            contentResolver
        }
        observedResolver = resolver
        listOf(
            SettingsExt.Secure.AVIUM_CLIPBOARD_RULES,
            SettingsExt.Secure.AVIUM_CLIPBOARD_MANAGED_SYSTEM_APPS,
            SettingsExt.Secure.AVIUM_CLIPBOARD_TEMP_DURATION_MINUTES,
        ).forEach { key ->
            resolver.registerContentObserver(
                Settings.Secure.getUriFor(key),
                false,
                settingsObserver,
            )
        }
    }

    private fun unregisterSettingsObserver() {
        val resolver = observedResolver ?: return
        observedResolver = null
        try {
            resolver.unregisterContentObserver(settingsObserver)
        } catch (_: RuntimeException) {
        }
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    private fun runOnWorker(block: () -> Unit) {
        if (worker.isShutdown) return
        try {
            worker.execute(block)
        } catch (_: RejectedExecutionException) {
        }
    }

    private fun parseTargetFromIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        val pkg = intent.getStringExtra(ClipboardAccessManager.EXTRA_PACKAGE_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: intent.getStringExtra(EXTRA_GENERIC_PACKAGE_NAME)?.takeIf { it.isNotBlank() }
            ?: intent.getStringExtra(Intent.EXTRA_PACKAGE_NAME)?.takeIf { it.isNotBlank() }
            ?: return false
        val userHandle = intent.getParcelableExtra(Intent.EXTRA_USER, UserHandle::class.java)
        val fallbackUserId = intent.getIntExtra(
            EXTRA_GENERIC_USER_ID,
            userHandle?.identifier ?: UserHandle.myUserId(),
        )
        val userId = intent.getIntExtra(ClipboardAccessManager.EXTRA_USER_ID, fallbackUserId)
        if (!ClipboardProfileHelper.isAccessibleUser(this, userId)) {
            return false
        }
        val explicitOp = intent.getIntExtra(ClipboardAccessManager.EXTRA_OP, OP_BOTH)
        val resolvedOp = when {
            explicitOp == ClipboardAccessManager.OP_READ ||
                explicitOp == ClipboardAccessManager.OP_WRITE -> explicitOp
            intent.component?.className?.endsWith(ALIAS_READ_SUFFIX) == true ->
                ClipboardAccessManager.OP_READ
            intent.component?.className?.endsWith(ALIAS_WRITE_SUFFIX) == true ->
                ClipboardAccessManager.OP_WRITE
            else -> OP_BOTH
        }
        targetPackage = pkg
        targetUserId = userId
        targetOp = resolvedOp
        ClipboardLiveNotificationReceiver.cancelAlertNotification(this, pkg, userId)
        return true
    }

    private fun titleResForOp(op: Int): Int = when (op) {
        ClipboardAccessManager.OP_READ -> R.string.clipboard_read_label
        ClipboardAccessManager.OP_WRITE -> R.string.clipboard_write_label
        else -> R.string.clipboard_permission_title
    }

    private fun refresh() {
        if (!resumed || targetPackage.isBlank()) return
        val revision = ++generation
        val appContext = applicationContext
        val pkg = targetPackage
        val userId = targetUserId
        loading = true
        runOnWorker {
            val loaded = try {
                loadAppState(appContext, pkg, userId)
            } catch (_: RuntimeException) {
                null
            }
            mainHandler.post {
                if (!resumed || revision != generation) return@post
                if (loaded == null) {
                    finish()
                    return@post
                }
                uiState = loaded
                loading = false
            }
        }
    }

    private fun loadAppState(context: Context, packageName: String, userId: Int): AppPermissionState? {
        if (!ClipboardProfileHelper.isAccessibleUser(context, userId)) {
            return null
        }
        val handle = UserHandle.of(userId)
        val userContext = try {
            context.createContextAsUser(handle, 0)
        } catch (_: RuntimeException) {
            context
        }
        val pm = userContext.packageManager
        val appInfo = try {
            pm.getApplicationInfo(packageName, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }

        val manager = context.getSystemService(ClipboardAccessManager::class.java)
        if (manager?.isCoreExemptPackage(packageName, userId) == true) {
            return null
        }

        val label = pm.getApplicationLabel(appInfo).toString().ifBlank { packageName }
        val icon = try {
            val raw = pm.getApplicationIcon(appInfo)
            context.packageManager.getUserBadgedIcon(raw, handle)
        } catch (_: RuntimeException) {
            null
        }
        val isSys = (appInfo.flags and
            (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
        val isManaged = !isSys || (manager?.isSystemAppManaged(packageName, userId) == true)
        val readMode = manager?.getPolicy(packageName, ClipboardAccessManager.OP_READ, userId)
            ?: ClipboardAccessManager.MODE_ASK
        val readExpiry = manager?.getTemporaryExpiry(packageName, ClipboardAccessManager.OP_READ, userId)
            ?: 0L
        val writeMode = manager?.getPolicy(packageName, ClipboardAccessManager.OP_WRITE, userId)
            ?: ClipboardAccessManager.MODE_ASK
        val writeExpiry = manager?.getTemporaryExpiry(packageName, ClipboardAccessManager.OP_WRITE, userId)
            ?: 0L
        val tempMinutes = manager?.getTemporaryDurationMinutes(userId)
            ?: ClipboardAccessManager.DEFAULT_TEMP_DURATION_MINUTES
        val spaceLabel = ClipboardProfileHelper.resolveSpaceLabel(context, userId)

        return AppPermissionState(
            packageName = packageName,
            userId = userId,
            spaceLabel = spaceLabel,
            label = label,
            icon = icon,
            isSystemApp = isSys,
            isManaged = isManaged,
            readMode = readMode,
            readExpiryMs = readExpiry,
            writeMode = writeMode,
            writeExpiryMs = writeExpiry,
            tempDurationMinutes = tempMinutes,
        )
    }

    private fun setSystemAppManaged(managed: Boolean) {
        val current = uiState ?: return
        uiState = current.copy(isManaged = managed)
        val appContext = applicationContext
        runOnWorker {
            val ok = try {
                appContext.getSystemService(ClipboardAccessManager::class.java)
                    ?.setSystemAppManaged(current.packageName, managed, current.userId) == true
            } catch (_: RuntimeException) {
                false
            }
            mainHandler.post {
                if (!ok) {
                    Toast.makeText(appContext, R.string.clipboard_save_failed, Toast.LENGTH_SHORT)
                        .show()
                }
                if (resumed) refresh()
            }
        }
    }

    private fun setPolicy(op: Int, mode: Int, refreshedTemp: Boolean = false) {
        val current = uiState ?: return
        val duration = if (mode == ClipboardAccessManager.MODE_ALLOW_TEMPORARY) {
            current.tempDurationMinutes.toLong()
        } else {
            0L
        }
        val optimisticExpiry = if (mode == ClipboardAccessManager.MODE_ALLOW_TEMPORARY) {
            System.currentTimeMillis() + current.tempDurationMinutes * 60_000L
        } else {
            0L
        }
        uiState = if (op == ClipboardAccessManager.OP_READ) {
            current.copy(readMode = mode, readExpiryMs = optimisticExpiry)
        } else {
            current.copy(writeMode = mode, writeExpiryMs = optimisticExpiry)
        }
        val appContext = applicationContext
        val durationMinutes = current.tempDurationMinutes
        runOnWorker {
            val ok = try {
                appContext.getSystemService(ClipboardAccessManager::class.java)
                    ?.setPolicy(current.packageName, op, mode, duration, current.userId) == true
            } catch (_: RuntimeException) {
                false
            }
            mainHandler.post {
                if (!ok) {
                    Toast.makeText(appContext, R.string.clipboard_save_failed, Toast.LENGTH_SHORT)
                        .show()
                } else if (refreshedTemp) {
                    Toast.makeText(
                        appContext,
                        appContext.getString(R.string.clipboard_temp_refreshed_toast, durationMinutes),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                if (resumed) refresh()
            }
        }
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
    @Composable
    private fun AppClipboardPermissionScreen(
        loading: Boolean,
        state: AppPermissionState?,
        targetOp: Int,
        onBack: () -> Unit,
        onToggleSystemManaged: (Boolean) -> Unit,
        onSelectPolicy: (Int, Int, Boolean) -> Unit,
        onOpenAllApps: () -> Unit,
        onOpenLogs: () -> Unit,
    ) {
        val showRead = targetOp != ClipboardAccessManager.OP_WRITE
        val showWrite = targetOp != ClipboardAccessManager.OP_READ
        val fastEffects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        val defaultSpatial = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.unit.IntSize>()

        // Tick every 15s only while an active temporary grant is shown so countdown stays live.
        var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
        val hasActiveTemp = state != null && state.isManaged && (
            (showRead && state.readMode == ClipboardAccessManager.MODE_ALLOW_TEMPORARY && state.readExpiryMs > nowMs) ||
                (showWrite && state.writeMode == ClipboardAccessManager.MODE_ALLOW_TEMPORARY && state.writeExpiryMs > nowMs)
            )
        DisposableEffect(state?.readExpiryMs, state?.writeExpiryMs, hasActiveTemp) {
            nowMs = System.currentTimeMillis()
            if (!hasActiveTemp) {
                onDispose {}
            } else {
                val ticker = object : Runnable {
                    override fun run() {
                        nowMs = System.currentTimeMillis()
                        mainHandler.postDelayed(this, 15_000L)
                    }
                }
                mainHandler.postDelayed(ticker, 15_000L)
                onDispose { mainHandler.removeCallbacks(ticker) }
            }
        }

        PermissionSettingsScaffold(
            title = stringResource(titleResForOp(targetOp)),
            onBack = onBack,
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp),
            ) {
                if (loading && state == null) {
                    item(key = "loading") {
                        SettingsCardGroup {
                            SettingsPreferenceItem(
                                title = stringResource(R.string.clipboard_loading),
                                position = SettingsCardPosition.Single,
                                trailing = { SettingsLoadingIndicator() },
                            )
                        }
                    }
                    return@LazyColumn
                }

                val app = state ?: return@LazyColumn

                // Large centered App Header matching AOSP App Info -> Permissions -> <Permission>
                item(key = "app_large_header") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (app.icon != null) {
                            DrawableImage(
                                drawable = app.icon,
                                contentDescription = null,
                                size = 56.dp,
                            )
                            Spacer(Modifier.height(12.dp))
                        }
                        Text(
                            text = app.label,
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontWeight = FontWeight.Medium,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = app.packageName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(12.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (!app.spaceLabel.isNullOrBlank()) {
                                HeaderStatusPill(
                                    text = app.spaceLabel,
                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                            }
                            if (app.isSystemApp) {
                                HeaderStatusPill(
                                    text = stringResource(R.string.clipboard_system_app_badge),
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            }
                            if (app.isManaged) {
                                if (showRead) {
                                    val readEffective = effectiveMode(app.readMode, app.readExpiryMs, nowMs)
                                    val (readBg, readFg) = modePillColors(readEffective)
                                    HeaderStatusPill(
                                        text = if (showWrite) {
                                            stringResource(
                                                R.string.clipboard_header_read_chip,
                                                shortPolicyLabel(readEffective, app.readExpiryMs, nowMs),
                                            )
                                        } else {
                                            shortPolicyLabel(readEffective, app.readExpiryMs, nowMs)
                                        },
                                        containerColor = readBg,
                                        contentColor = readFg,
                                    )
                                }
                                if (showWrite) {
                                    val writeEffective = effectiveMode(app.writeMode, app.writeExpiryMs, nowMs)
                                    val (writeBg, writeFg) = modePillColors(writeEffective)
                                    HeaderStatusPill(
                                        text = if (showRead) {
                                            stringResource(
                                                R.string.clipboard_header_write_chip,
                                                shortPolicyLabel(writeEffective, app.writeExpiryMs, nowMs),
                                            )
                                        } else {
                                            shortPolicyLabel(writeEffective, app.writeExpiryMs, nowMs)
                                        },
                                        containerColor = writeBg,
                                        contentColor = writeFg,
                                    )
                                }
                            } else {
                                HeaderStatusPill(
                                    text = stringResource(R.string.clipboard_system_default_allowed),
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                    }
                }

                if (app.isSystemApp) {
                    item(key = "system_manage_switch") {
                        SettingsCardGroup {
                            SettingsSwitchItem(
                                title = stringResource(R.string.clipboard_system_manage_switch_title),
                                summary = stringResource(R.string.clipboard_system_manage_switch_summary),
                                checked = app.isManaged,
                                onCheckedChange = onToggleSystemManaged,
                                position = SettingsCardPosition.Single,
                            )
                        }
                    }
                    item(key = "system_unmanaged_hint") {
                        AnimatedVisibility(
                            visible = !app.isManaged,
                            enter = fadeIn(fastEffects) + expandVertically(defaultSpatial),
                            exit = fadeOut(fastEffects) + shrinkVertically(defaultSpatial),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Info,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .padding(top = 2.dp)
                                            .size(20.dp),
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        text = stringResource(R.string.clipboard_system_unmanaged_hint),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "policy_sections") {
                    AnimatedVisibility(
                        visible = app.isManaged,
                        enter = fadeIn(fastEffects) + expandVertically(defaultSpatial),
                        exit = fadeOut(fastEffects) + shrinkVertically(defaultSpatial),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            if (showRead) {
                                PolicyRadioSection(
                                    header = stringResource(R.string.clipboard_read_access_header),
                                    selectedMode = app.readMode,
                                    expiryMs = app.readExpiryMs,
                                    nowMs = nowMs,
                                    tempDurationMinutes = app.tempDurationMinutes,
                                    onSelect = { mode, refreshed ->
                                        onSelectPolicy(ClipboardAccessManager.OP_READ, mode, refreshed)
                                    },
                                )
                            }
                            if (showWrite) {
                                PolicyRadioSection(
                                    header = stringResource(R.string.clipboard_write_access_header),
                                    selectedMode = app.writeMode,
                                    expiryMs = app.writeExpiryMs,
                                    nowMs = nowMs,
                                    tempDurationMinutes = app.tempDurationMinutes,
                                    onSelect = { mode, refreshed ->
                                        onSelectPolicy(ClipboardAccessManager.OP_WRITE, mode, refreshed)
                                    },
                                )
                            }
                        }
                    }
                }

                // Footer links matching AOSP AppPermissionFragment (mFooterLink1 / mFooterLink2)
                item(key = "footer_links") {
                    Spacer(Modifier.height(20.dp))
                    SettingsCardGroup {
                        SettingsPreferenceItem(
                            title = stringResource(R.string.clipboard_footer_all_apps),
                            position = SettingsCardPosition.First,
                            onClick = onOpenAllApps,
                            trailing = { SettingsChevronIcon() },
                        )
                        SettingsPreferenceItem(
                            title = stringResource(R.string.clipboard_footer_view_logs),
                            position = SettingsCardPosition.Last,
                            onClick = onOpenLogs,
                            trailing = { SettingsChevronIcon() },
                        )
                    }
                }
            }
        }
    }

    private fun effectiveMode(mode: Int, expiryMs: Long, nowMs: Long): Int =
        if (mode == ClipboardAccessManager.MODE_ALLOW_TEMPORARY && expiryMs <= nowMs) {
            ClipboardAccessManager.MODE_ASK
        } else {
            mode
        }

    @Composable
    private fun modePillColors(mode: Int) = when (mode) {
        ClipboardAccessManager.MODE_ALLOW_ALWAYS,
        ClipboardAccessManager.MODE_ALLOW_FOREGROUND,
        ClipboardAccessManager.MODE_ALLOW_TEMPORARY ->
            MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        ClipboardAccessManager.MODE_DENY_ALWAYS ->
            MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        else ->
            MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
    }

    @Composable
    private fun shortPolicyLabel(mode: Int, expiryMs: Long, nowMs: Long): String = when (mode) {
        ClipboardAccessManager.MODE_ALLOW_ALWAYS ->
            stringResource(R.string.clipboard_policy_allow_always)
        ClipboardAccessManager.MODE_ALLOW_FOREGROUND ->
            stringResource(R.string.clipboard_policy_allow_foreground)
        ClipboardAccessManager.MODE_ALLOW_TEMPORARY -> {
            val remainingMin = ((expiryMs - nowMs + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
            stringResource(R.string.clipboard_policy_allow_temporary_remaining, remainingMin)
        }
        ClipboardAccessManager.MODE_DENY_ALWAYS ->
            stringResource(R.string.clipboard_policy_deny_always)
        else -> stringResource(R.string.clipboard_policy_ask)
    }

    @Composable
    private fun HeaderStatusPill(
        text: String,
        containerColor: androidx.compose.ui.graphics.Color,
        contentColor: androidx.compose.ui.graphics.Color,
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = containerColor,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun PolicyRadioSection(
        header: String,
        selectedMode: Int,
        expiryMs: Long,
        nowMs: Long,
        tempDurationMinutes: Int,
        onSelect: (Int, Boolean) -> Unit,
    ) {
        val view = LocalView.current
        val currentMode = effectiveMode(selectedMode, expiryMs, nowMs)
        val remainingMinutes = if (currentMode == ClipboardAccessManager.MODE_ALLOW_TEMPORARY &&
            expiryMs > nowMs
        ) {
            ((expiryMs - nowMs + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
        } else {
            null
        }

        val options = listOf(
            Triple(
                ClipboardAccessManager.MODE_ALLOW_ALWAYS,
                stringResource(R.string.clipboard_policy_allow_always),
                null,
            ),
            Triple(
                ClipboardAccessManager.MODE_ALLOW_FOREGROUND,
                stringResource(R.string.clipboard_policy_allow_foreground),
                null,
            ),
            Triple(
                ClipboardAccessManager.MODE_ALLOW_TEMPORARY,
                stringResource(
                    R.string.clipboard_policy_allow_temporary_minutes,
                    tempDurationMinutes,
                ),
                remainingMinutes?.let {
                    stringResource(R.string.clipboard_policy_allow_temporary_remaining, it)
                },
            ),
            Triple(
                ClipboardAccessManager.MODE_ASK,
                stringResource(R.string.clipboard_policy_ask),
                null,
            ),
            Triple(
                ClipboardAccessManager.MODE_DENY_ALWAYS,
                stringResource(R.string.clipboard_policy_deny_always),
                null,
            ),
        )

        val fastEffectsColor = MaterialTheme.motionScheme.fastEffectsSpec<androidx.compose.ui.graphics.Color>()
        val fastSpatialDp = MaterialTheme.motionScheme.fastSpatialSpec<Dp>()

        SettingsSectionHeader(title = header)
        SettingsCardGroup {
            options.forEachIndexed { index, (mode, label, summary) ->
                val isSelected = currentMode == mode
                val position = cardPositionFor(index, options.size)
                val targetTop = when {
                    position == SettingsCardPosition.Single || position == SettingsCardPosition.First -> 20.dp
                    isSelected -> 14.dp
                    else -> 4.dp
                }
                val targetBottom = when {
                    position == SettingsCardPosition.Single || position == SettingsCardPosition.Last -> 20.dp
                    isSelected -> 14.dp
                    else -> 4.dp
                }
                val topRadius by animateDpAsState(targetTop, fastSpatialDp, label = "radioTopRadius")
                val bottomRadius by animateDpAsState(targetBottom, fastSpatialDp, label = "radioBottomRadius")
                val shape = RoundedCornerShape(
                    topStart = topRadius.coerceAtLeast(0.dp),
                    topEnd = topRadius.coerceAtLeast(0.dp),
                    bottomStart = bottomRadius.coerceAtLeast(0.dp),
                    bottomEnd = bottomRadius.coerceAtLeast(0.dp),
                )
                val containerColor by animateColorAsState(
                    targetValue = if (isSelected) {
                        if (mode == ClipboardAccessManager.MODE_DENY_ALWAYS) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        }
                    } else {
                        MaterialTheme.colorScheme.surfaceBright
                    },
                    animationSpec = fastEffectsColor,
                    label = "radioContainerColor",
                )
                val titleColor by animateColorAsState(
                    targetValue = if (isSelected) {
                        if (mode == ClipboardAccessManager.MODE_DENY_ALWAYS) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        }
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    animationSpec = fastEffectsColor,
                    label = "radioTitleColor",
                )
                val radioSelectedColor = if (mode == ClipboardAccessManager.MODE_DENY_ALWAYS) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                }

                Surface(
                    shape = shape,
                    color = containerColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .selectable(
                            selected = isSelected,
                            role = Role.RadioButton,
                            onClick = {
                                val refreshingTemp = isSelected &&
                                    mode == ClipboardAccessManager.MODE_ALLOW_TEMPORARY
                                if (!isSelected || refreshingTemp) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    onSelect(mode, refreshingTemp)
                                }
                            },
                        ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 64.dp)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = null,
                            colors = RadioButtonDefaults.colors(
                                selectedColor = radioSelectedColor,
                            ),
                        )
                        Spacer(Modifier.width(16.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = titleColor,
                            )
                            if (!summary.isNullOrEmpty()) {
                                Text(
                                    text = summary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isSelected) {
                                        titleColor.copy(alpha = 0.85f)
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val OP_BOTH = 0
        private const val ALIAS_READ_SUFFIX = "AppClipboardReadPermissionAlias"
        private const val ALIAS_WRITE_SUFFIX = "AppClipboardWritePermissionAlias"
        private const val EXTRA_GENERIC_PACKAGE_NAME = "org.avium.permission.extra.PACKAGE_NAME"
        private const val EXTRA_GENERIC_USER_ID = "org.avium.permission.extra.USER_ID"
    }
}
