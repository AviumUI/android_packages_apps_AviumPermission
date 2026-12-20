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

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.avium.appselector.AppProfileTab
import org.avium.appselector.AppSelectionBehavior
import org.avium.appselector.AppSelectorConfig
import org.avium.appselector.AppSelectorRepository
import org.avium.appselector.AppSelectorScreen
import org.avium.appselector.AppSelectorStyle
import org.avium.appselector.SelectableApp
import org.avium.permission.R
import org.avium.permission.store.LaunchGrantKey
import org.avium.permission.store.LaunchGrantProviderClient
import org.avium.permission.ui.compose.AviumPermissionTheme
import org.avium.permission.ui.compose.DrawableImage
import org.avium.permission.ui.compose.HideNonSystemOverlaysInDialog
import org.avium.permission.ui.compose.PermissionSettingsScaffold
import org.avium.permission.ui.clipboard.ClipboardProfileHelper
import org.avium.permission.ui.compose.SettingsCardGroup
import org.avium.permission.ui.compose.SettingsChevronIcon
import org.avium.permission.ui.compose.SettingsCardPosition
import org.avium.permission.ui.compose.SettingsLoadingIndicator
import org.avium.permission.ui.compose.SettingsPreferenceItem
import org.avium.permission.ui.compose.SettingsSectionHeader
import org.avium.permission.ui.compose.SettingsSwitchItem
import org.avium.permission.ui.compose.animateSettingsItem
import org.avium.permission.ui.compose.cardPositionFor
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

class AppLaunchGrantsActivity : ComponentActivity() {
    private data class RowItem(
        val entry: JSONObject,
        val key: String,
        val decision: String,
        val source: String,
        val target: String,
        val targetIcon: Drawable?,
        val scope: String,
        val sourceGroup: String,
        val search: String,
    )

    private data class PickedRuleApp(
        val selectionKey: String,
        val packageName: String,
        val userId: Int,
        val label: String,
        val spaceLabel: String,
    ) {
        val displayTitle: String get() = "$label · $spaceLabel"
    }

    private enum class AddRuleStep {
        SOURCE,
        TARGET,
        POLICY,
    }

    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var generation = 0
    private var started = false
    private var owner = 0

    private var interceptionEnabled by mutableStateOf(true)
    private var loggingEnabled by mutableStateOf(true)
    private var logCount by mutableIntStateOf(0)
    private var query by mutableStateOf("")
    private var policyFilter by mutableStateOf(FILTER_ALL)
    private var loaded by mutableStateOf(false)
    private var rows by mutableStateOf<List<RowItem>?>(null)
    private var showPolicyFilterDialog by mutableStateOf(false)
    private var selectedRule by mutableStateOf<RowItem?>(null)
    private var revokeGroupTarget by mutableStateOf<List<RowItem>?>(null)
    private var showClearAllDialog by mutableStateOf(false)

    private var addRuleStep by mutableStateOf<AddRuleStep?>(null)
    private var addRuleSource by mutableStateOf<PickedRuleApp?>(null)
    private var addRuleTarget by mutableStateOf<PickedRuleApp?>(null)
    private var addRulePolicy by mutableStateOf(LaunchGrantKey.DECISION_ALLOW)

    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            refresh()
        }
    }

    private val toggleObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            refreshToggle()
        }
    }

    private val profiles = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Do not keep private app names visible after the space is locked.
            clearVisibleState()
            refresh()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        title = getString(R.string.launch_grants_title)
        window.addSystemFlags(WindowManager.LayoutParams.SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS)
        query = savedInstanceState?.getString("query") ?: ""
        policyFilter = savedInstanceState?.getString("policyFilter") ?: FILTER_ALL
        val users = getSystemService(UserManager::class.java)
        val current = UserHandle.myUserId()
        owner = users.getProfileParent(current)?.id ?: current

        setContent {
            AviumPermissionTheme {
                AppLaunchGrantsScreen(
                    interceptionEnabled = interceptionEnabled,
                    loggingEnabled = loggingEnabled,
                    logCount = logCount,
                    loaded = loaded,
                    rows = rows,
                    query = query,
                    policyFilter = policyFilter,
                    showPolicyFilterDialog = showPolicyFilterDialog,
                    selectedRule = selectedRule,
                    revokeGroupTarget = revokeGroupTarget,
                    showClearAllDialog = showClearAllDialog,
                    addRuleStep = addRuleStep,
                    addRuleSource = addRuleSource,
                    addRuleTarget = addRuleTarget,
                    addRulePolicy = addRulePolicy,
                    onBack = { finish() },
                    onToggleInterception = { enabled -> updateInterceptionEnabled(enabled) },
                    onToggleLogging = { enabled -> updateLoggingEnabled(enabled) },
                    onOpenLogs = { startActivity(Intent(this, AppLaunchLogActivity::class.java)) },
                    onQueryChange = { query = it },
                    onOpenPolicyFilter = { showPolicyFilterDialog = true },
                    onDismissPolicyFilter = { showPolicyFilterDialog = false },
                    onSelectPolicyFilter = { selected ->
                        policyFilter = selected
                        showPolicyFilterDialog = false
                    },
                    onOpenAddRule = { openAddRuleFlow() },
                    onDismissAddRule = { dismissAddRuleFlow() },
                    onPickAddRuleSource = { picked ->
                        val resolved = toPickedRuleApp(picked) ?: return@AppLaunchGrantsScreen
                        addRuleSource = resolved
                        addRuleTarget = null
                        addRuleStep = AddRuleStep.TARGET
                    },
                    onPickAddRuleTarget = { picked ->
                        val resolved = toPickedRuleApp(picked) ?: return@AppLaunchGrantsScreen
                        addRuleTarget = resolved
                        addRulePolicy = LaunchGrantKey.DECISION_ALLOW
                        addRuleStep = AddRuleStep.POLICY
                    },
                    onSelectAddRulePolicy = { addRulePolicy = it },
                    onBackAddRuleStep = {
                        when (addRuleStep) {
                            AddRuleStep.TARGET -> addRuleStep = AddRuleStep.SOURCE
                            AddRuleStep.POLICY -> addRuleStep = AddRuleStep.TARGET
                            else -> dismissAddRuleFlow()
                        }
                    },
                    onConfirmAddRule = {
                        val src = addRuleSource
                        val dst = addRuleTarget
                        val decision = addRulePolicy
                        dismissAddRuleFlow()
                        if (src != null && dst != null) {
                            addRule(src, dst, decision)
                        }
                    },
                    onRequestClearAll = { showClearAllDialog = true },
                    onDismissClearAll = { showClearAllDialog = false },
                    onConfirmClearAll = {
                        showClearAllDialog = false
                        clearAllRules()
                    },
                    onSelectRule = { selectedRule = it },
                    onDismissRule = { selectedRule = null },
                    onToggleRuleDecision = { row ->
                        selectedRule = null
                        val next = if (row.decision == LaunchGrantKey.DECISION_DENY) {
                            LaunchGrantKey.DECISION_ALLOW
                        } else {
                            LaunchGrantKey.DECISION_DENY
                        }
                        updateRuleDecision(row, next)
                    },
                    onRequestRevokeGroup = { revokeGroupTarget = it },
                    onDismissRevokeGroup = { revokeGroupTarget = null },
                    onRevoke = { target ->
                        selectedRule = null
                        revokeGroupTarget = null
                        revoke(target)
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        started = true
        contentResolver.registerContentObserver(
            LaunchGrantProviderClient.uri,
            true,
            observer,
            owner,
        )
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(LaunchGrantKey.SETTING_INTERCEPTION_ENABLED),
            false,
            toggleObserver,
            owner,
        )
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(LaunchGrantKey.SETTING_LOGGING_ENABLED),
            false,
            toggleObserver,
            owner,
        )
        registerReceiver(
            profiles,
            IntentFilter().apply {
                addAction(Intent.ACTION_PROFILE_UNAVAILABLE)
                addAction(Intent.ACTION_PROFILE_AVAILABLE)
                addAction(Intent.ACTION_PROFILE_INACCESSIBLE)
                addAction(Intent.ACTION_PROFILE_ACCESSIBLE)
                addAction(Intent.ACTION_PROFILE_REMOVED)
            },
            Context.RECEIVER_EXPORTED,
        )
        refreshToggle()
        refresh()
    }

    override fun onStop() {
        started = false
        generation++
        clearVisibleState()
        contentResolver.unregisterContentObserver(observer)
        contentResolver.unregisterContentObserver(toggleObserver)
        unregisterReceiver(profiles)
        super.onStop()
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("query", query)
        outState.putString("policyFilter", policyFilter)
        super.onSaveInstanceState(outState)
    }

    private fun clearVisibleState() {
        showPolicyFilterDialog = false
        selectedRule = null
        revokeGroupTarget = null
        showClearAllDialog = false
        dismissAddRuleFlow()
        loaded = false
        rows = null
    }

    private fun dismissAddRuleFlow() {
        addRuleStep = null
        addRuleSource = null
        addRuleTarget = null
    }

    private fun refreshToggle() {
        interceptionEnabled = LaunchGrantProviderClient.isInterceptionEnabled(applicationContext, owner)
        loggingEnabled = LaunchGrantProviderClient.isLoggingEnabled(applicationContext, owner)
    }

    private fun updateLoggingEnabled(enabled: Boolean) {
        val previous = loggingEnabled
        loggingEnabled = enabled
        val appContext = applicationContext
        val activeProfiles = ClipboardProfileHelper.activeProfiles(appContext)
        worker.execute {
            var allSaved = true
            for (profile in activeProfiles) {
                if (!LaunchGrantProviderClient.setLoggingEnabled(appContext, profile.userId, enabled)) {
                    allSaved = false
                }
            }
            handler.post {
                if (started && !allSaved) {
                    loggingEnabled = previous
                    Toast.makeText(
                        appContext,
                        R.string.launch_grants_toggle_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    private fun updateInterceptionEnabled(enabled: Boolean) {
        val previous = interceptionEnabled
        interceptionEnabled = enabled
        val appContext = applicationContext
        worker.execute {
            val saved = LaunchGrantProviderClient.setInterceptionEnabled(appContext, owner, enabled)
            handler.post {
                if (started && !saved) {
                    interceptionEnabled = previous
                    Toast.makeText(
                        appContext,
                        R.string.launch_grants_toggle_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    private fun openAddRuleFlow() {
        addRuleSource = null
        addRuleTarget = null
        addRulePolicy = LaunchGrantKey.DECISION_ALLOW
        addRuleStep = AddRuleStep.SOURCE
    }

    private fun toPickedRuleApp(app: SelectableApp): PickedRuleApp? {
        val userHandle = AppSelectorRepository.resolveUser(applicationContext, app.selectionKey)
            ?: return null
        val users = getSystemService(UserManager::class.java)
        val userId = userHandle.identifier
        return PickedRuleApp(
            selectionKey = app.selectionKey,
            packageName = app.packageName,
            userId = userId,
            label = app.appName.ifBlank { app.packageName },
            spaceLabel = spaceDisplay(applicationContext, users, userId),
        )
    }

    private fun addRule(source: PickedRuleApp, target: PickedRuleApp, decision: String) {
        val appContext = applicationContext
        worker.execute {
            val record = LaunchGrantKey.buildAppPairRecord(
                context = appContext,
                sourcePackage = source.packageName,
                sourceUser = source.userId,
                targetPackage = target.packageName,
                targetUser = target.userId,
                decision = decision,
            )
            val saved = record != null && LaunchGrantProviderClient.save(appContext, owner, record)
            handler.post {
                if (started) {
                    Toast.makeText(
                        appContext,
                        if (saved) R.string.launch_grants_rule_saved
                        else R.string.launch_grants_rule_save_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                    if (saved) refresh()
                }
            }
        }
    }

    private fun updateRuleDecision(row: RowItem, decision: String) {
        val appContext = applicationContext
        worker.execute {
            val updated = LaunchGrantProviderClient.updateDecision(appContext, owner, row.key, decision)
            handler.post {
                if (started) {
                    Toast.makeText(
                        appContext,
                        if (updated) R.string.launch_grants_rule_updated
                        else R.string.launch_grants_rule_save_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                    if (updated) refresh()
                }
            }
        }
    }

    private fun clearAllRules() {
        val appContext = applicationContext
        worker.execute {
            val cleared = LaunchGrantProviderClient.clear(appContext, owner)
            handler.post {
                if (started) {
                    if (cleared) rows = emptyList()
                    Toast.makeText(
                        appContext,
                        if (cleared) R.string.launch_grants_cleared
                        else R.string.launch_grants_revoke_failed,
                        Toast.LENGTH_LONG,
                    ).show()
                    refresh()
                }
            }
        }
    }

    private fun spaceDisplay(context: Context, users: UserManager, userId: Int): String {
        val info = users.getUserInfo(userId)
        val type = when {
            info?.isPrivateProfile == true -> R.string.profile_private
            info?.isCloneProfile == true -> R.string.profile_clone
            info?.isManagedProfile == true -> R.string.profile_work
            else -> R.string.profile_main
        }
        return context.getString(type) + " (#$userId)"
    }

    private fun refresh() {
        if (!started) return
        val revision = ++generation
        val appContext = applicationContext
        worker.execute {
            val loadedRows = try {
                val users = appContext.getSystemService(UserManager::class.java)
                val hostPm = appContext.packageManager
                LaunchGrantProviderClient.list(appContext, owner).mapNotNull { entry ->
                    val sourceUser = entry.getInt("sourceUser")
                    val targetUser = entry.getInt("targetUser")
                    // Never show a reused user's old grants as belonging to the new space.
                    fun visible(id: Int, serial: Long): Boolean {
                        val handle = UserHandle.of(id)
                        return users.getSerialNumberForUser(handle) == serial
                            && users.isUserUnlocked(handle) && !users.isQuietModeEnabled(handle)
                    }
                    if (!visible(sourceUser, entry.getLong("sourceSerial"))
                        || !visible(targetUser, entry.getLong("targetSerial"))
                    ) return@mapNotNull null
                    val sourcePackage = entry.getString("sourcePackage")
                    val targetPackage = entry.getString("targetPackage")
                    val key = entry.getString("key")
                    val decision = LaunchGrantKey.normalizeDecision(
                        entry.optString("decision", LaunchGrantKey.DECISION_ALLOW),
                    )
                    fun appLabel(pkg: String, user: Int): String = try {
                        val pm = appContext.createContextAsUser(UserHandle.of(user), 0).packageManager
                        pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString()
                    } catch (_: PackageManager.NameNotFoundException) {
                        pkg
                    }
                    fun appIcon(pkg: String, user: Int): Drawable? = try {
                        val handle = UserHandle.of(user)
                        val pm = appContext.createContextAsUser(handle, 0).packageManager
                        hostPm.getUserBadgedIcon(pm.getApplicationIcon(pkg), handle)
                    } catch (_: Exception) {
                        null
                    }
                    val source = appLabel(sourcePackage, sourceUser) + " · " +
                        spaceDisplay(appContext, users, sourceUser)
                    val target = appLabel(targetPackage, targetUser) + " · " +
                        spaceDisplay(appContext, users, targetUser)
                    val scope = LaunchGrantText.scope(appContext, entry.getJSONObject("scope"))
                    RowItem(
                        entry = entry,
                        key = key,
                        decision = decision,
                        source = source,
                        target = target,
                        targetIcon = appIcon(targetPackage, targetUser),
                        scope = scope,
                        sourceGroup = "$sourceUser:$sourcePackage",
                        search = "$source $target $scope $sourcePackage $targetPackage",
                    )
                }.sortedWith(compareBy({ it.source }, { it.target }, { it.scope }))
            } catch (e: Exception) {
                android.util.Log.w("AppLaunchGrants", "Unable to load authorization rules", e)
                null
            }
            val loadedLogCount = try {
                val activeProfiles = ClipboardProfileHelper.activeProfiles(appContext)
                val accessibleUserIds = activeProfiles.map { it.userId }.toSet()
                activeProfiles.sumOf { profile ->
                    LaunchGrantProviderClient.listLogs(appContext, profile.userId).count { obj ->
                        val callerUser = obj.optInt("callerUserId", profile.userId)
                        val targetUser = obj.optInt("targetUserId", callerUser)
                        callerUser in accessibleUserIds && targetUser in accessibleUserIds
                    }
                }
            } catch (_: Exception) {
                0
            }
            handler.post {
                if (started && generation == revision) {
                    rows = loadedRows
                    logCount = loadedLogCount
                    loaded = true
                }
            }
        }
    }

    private fun revoke(targetRows: List<RowItem>) {
        val appContext = applicationContext
        worker.execute {
            val keys = targetRows.map { it.key }
            val success = if (keys.size == 1) {
                LaunchGrantProviderClient.revoke(appContext, owner, keys[0])
            } else {
                LaunchGrantProviderClient.revokeMany(appContext, owner, keys)
            }
            handler.post {
                if (started) {
                    if (success) {
                        val removedSet = keys.toSet()
                        rows = rows?.filterNot { it.key in removedSet }
                    }
                    Toast.makeText(
                        appContext,
                        if (success) R.string.launch_grants_revoked
                        else R.string.launch_grants_revoke_failed,
                        Toast.LENGTH_LONG,
                    ).show()
                    refresh()
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun AppLaunchGrantsScreen(
        interceptionEnabled: Boolean,
        loggingEnabled: Boolean,
        logCount: Int,
        loaded: Boolean,
        rows: List<RowItem>?,
        query: String,
        policyFilter: String,
        showPolicyFilterDialog: Boolean,
        selectedRule: RowItem?,
        revokeGroupTarget: List<RowItem>?,
        showClearAllDialog: Boolean,
        addRuleStep: AddRuleStep?,
        addRuleSource: PickedRuleApp?,
        addRuleTarget: PickedRuleApp?,
        addRulePolicy: String,
        onBack: () -> Unit,
        onToggleInterception: (Boolean) -> Unit,
        onToggleLogging: (Boolean) -> Unit,
        onOpenLogs: () -> Unit,
        onQueryChange: (String) -> Unit,
        onOpenPolicyFilter: () -> Unit,
        onDismissPolicyFilter: () -> Unit,
        onSelectPolicyFilter: (String) -> Unit,
        onOpenAddRule: () -> Unit,
        onDismissAddRule: () -> Unit,
        onPickAddRuleSource: (SelectableApp) -> Unit,
        onPickAddRuleTarget: (SelectableApp) -> Unit,
        onSelectAddRulePolicy: (String) -> Unit,
        onBackAddRuleStep: () -> Unit,
        onConfirmAddRule: () -> Unit,
        onRequestClearAll: () -> Unit,
        onDismissClearAll: () -> Unit,
        onConfirmClearAll: () -> Unit,
        onSelectRule: (RowItem) -> Unit,
        onDismissRule: () -> Unit,
        onToggleRuleDecision: (RowItem) -> Unit,
        onRequestRevokeGroup: (List<RowItem>) -> Unit,
        onDismissRevokeGroup: () -> Unit,
        onRevoke: (List<RowItem>) -> Unit,
    ) {
        val focusManager = LocalFocusManager.current
        val fastEffects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        val fastSpatial = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
        val activePickerStep = when (addRuleStep) {
            AddRuleStep.SOURCE, AddRuleStep.TARGET -> addRuleStep
            else -> null
        }
        val pickerBackScope = rememberCoroutineScope()
        val pickerBackProgress = remember { Animatable(0f) }
        var pickerBackEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
        val maxPickerShiftPx = with(LocalDensity.current) { 20.dp.toPx() }

        PredictiveBackHandler(enabled = activePickerStep != null) { progressFlow: Flow<BackEventCompat> ->
            try {
                progressFlow.collect { event ->
                    pickerBackEdge = event.swipeEdge
                    pickerBackProgress.snapTo(event.progress.coerceIn(0f, 1f))
                }
                pickerBackProgress.snapTo(0f)
                onBackAddRuleStep()
            } catch (_: CancellationException) {
                pickerBackScope.launch {
                    pickerBackProgress.animateTo(0f, animationSpec = fastSpatial)
                }
            }
        }

        AnimatedContent(
            targetState = activePickerStep,
            transitionSpec = { fadeIn(fastEffects) togetherWith fadeOut(fastEffects) },
            label = "launchGrantsPickerOverlay",
        ) { pickerStep ->
            if (pickerStep != null) {
                val isSourceStep = pickerStep == AddRuleStep.SOURCE
                val pickerTitle = stringResource(
                    if (isSourceStep) R.string.launch_grants_pick_source
                    else R.string.launch_grants_pick_target,
                )
                val excludedKey = if (isSourceStep) null else addRuleSource?.selectionKey
                val selectorConfig = remember(pickerTitle, excludedKey) {
                    AppSelectorConfig(
                        title = pickerTitle,
                        style = AppSelectorStyle.FULLSCREEN,
                        behavior = AppSelectionBehavior.SinglePick,
                        profiles = AppProfileTab.ALL,
                        showPackageName = true,
                        showSearchBar = true,
                        showAlphabetRail = true,
                        appFilter = excludedKey?.let { key ->
                            { app -> app.selectionKey != key }
                        },
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val p = pickerBackProgress.value
                                val shiftSign = if (pickerBackEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
                                val scale = 1f - p * 0.06f
                                scaleX = scale
                                scaleY = scale
                                alpha = 1f - p * 0.15f
                                translationX = shiftSign * p * maxPickerShiftPx
                            },
                    ) {
                        AppSelectorScreen(
                            config = selectorConfig,
                            onAppPicked = { app ->
                                if (isSourceStep) {
                                    onPickAddRuleSource(app)
                                } else {
                                    onPickAddRuleTarget(app)
                                }
                            },
                            onClose = onBackAddRuleStep,
                        )
                    }
                }
            } else {
                PermissionSettingsScaffold(
                    title = stringResource(R.string.launch_grants_title),
                    onBack = onBack,
                ) { padding ->
            if (!loaded) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                ) {
                    item(key = "loading") {
                        Box(
                            modifier = Modifier.padding(horizontal = 16.dp),
                        ) {
                            SettingsPreferenceItem(
                                title = stringResource(R.string.launch_grants_loading),
                                position = SettingsCardPosition.Single,
                                trailing = { SettingsLoadingIndicator() },
                            )
                        }
                    }
                }
            } else {
                val allRows = rows.orEmpty()
                val visible = rows?.filter { row ->
                    val matchesQuery = query.isBlank() ||
                        row.search.contains(query.trim(), ignoreCase = true)
                    val matchesPolicy = when (policyFilter) {
                        FILTER_ALLOW -> row.decision == LaunchGrantKey.DECISION_ALLOW
                        FILTER_DENY -> row.decision == LaunchGrantKey.DECISION_DENY
                        else -> true
                    }
                    matchesQuery && matchesPolicy
                }
                val grouped = visible?.groupBy { it.sourceGroup }?.values?.toList().orEmpty()
                val isEmpty = visible.isNullOrEmpty()
                val hasAnyRules = allRows.isNotEmpty()
                val filterLabel = when (policyFilter) {
                    FILTER_ALLOW -> stringResource(R.string.launch_grants_filter_allow)
                    FILTER_DENY -> stringResource(R.string.launch_grants_filter_deny)
                    else -> stringResource(R.string.launch_grants_filter_all)
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                ) {
                    // Master controls card group: interception + logging + history
                    item(key = "master_toggle") {
                        SettingsCardGroup(
                            modifier = animateSettingsItem(
                                Modifier.padding(bottom = 8.dp),
                            ),
                        ) {
                            SettingsSwitchItem(
                                title = stringResource(R.string.launch_grants_interception_toggle),
                                summary = stringResource(
                                    if (interceptionEnabled) {
                                        R.string.launch_grants_interception_enabled_summary
                                    } else {
                                        R.string.launch_grants_interception_disabled_summary
                                    },
                                ),
                                checked = interceptionEnabled,
                                onCheckedChange = onToggleInterception,
                                position = SettingsCardPosition.First,
                            )
                            SettingsSwitchItem(
                                title = stringResource(R.string.launch_grants_logging_toggle),
                                summary = stringResource(R.string.launch_grants_logging_summary),
                                checked = loggingEnabled,
                                onCheckedChange = onToggleLogging,
                                position = SettingsCardPosition.Middle,
                            )
                            SettingsPreferenceItem(
                                title = stringResource(R.string.launch_log_title),
                                summary = if (logCount > 0) {
                                    stringResource(R.string.launch_log_entry_summary_count, logCount)
                                } else {
                                    stringResource(R.string.launch_log_entry_summary_empty)
                                },
                                position = SettingsCardPosition.Last,
                                onClick = onOpenLogs,
                                trailing = { SettingsChevronIcon() },
                            )
                        }
                    }
                    item(key = "header_explanation") {
                        Column(
                            modifier = animateSettingsItem(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp)
                                    .padding(bottom = 14.dp),
                            ),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.launch_grants_explanation),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(R.string.launch_grants_migration),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    // Inline search box
                    item(key = "search_bar") {
                        Box(
                            modifier = animateSettingsItem(
                                Modifier
                                    .padding(horizontal = 16.dp)
                                    .padding(bottom = 12.dp),
                            ),
                        ) {
                            TextField(
                                value = query,
                                onValueChange = onQueryChange,
                                singleLine = true,
                                placeholder = {
                                    Text(stringResource(R.string.launch_grants_filter_hint))
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.Search,
                                        contentDescription = null,
                                    )
                                },
                                trailingIcon = {
                                    AnimatedVisibility(
                                        visible = query.isNotEmpty(),
                                        enter = fadeIn(fastEffects) +
                                            scaleIn(initialScale = 0.7f, animationSpec = fastSpatial),
                                        exit = fadeOut(fastEffects) +
                                            scaleOut(targetScale = 0.7f, animationSpec = fastSpatial),
                                    ) {
                                        IconButton(onClick = { onQueryChange("") }) {
                                            Icon(
                                                imageVector = Icons.Filled.Close,
                                                contentDescription = stringResource(android.R.string.cancel),
                                            )
                                        }
                                    }
                                },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(
                                    onSearch = { focusManager.clearFocus() },
                                ),
                                shape = RoundedCornerShape(28.dp),
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = MaterialTheme.colorScheme.surfaceBright,
                                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceBright,
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent,
                                    disabledIndicatorColor = Color.Transparent,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    // Management actions card group: Filter + Add Rule + Clear All
                    item(key = "policy_filter") {
                        Box(
                            modifier = animateSettingsItem(
                                Modifier
                                    .padding(horizontal = 16.dp)
                                    .padding(bottom = 2.dp),
                            ),
                        ) {
                            SettingsPreferenceItem(
                                title = stringResource(R.string.launch_grants_policy_filter),
                                summary = stringResource(
                                    R.string.launch_grants_policy_filter_summary,
                                    filterLabel,
                                    visible?.size ?: 0,
                                ),
                                position = SettingsCardPosition.First,
                                onClick = onOpenPolicyFilter,
                            )
                        }
                    }
                    item(key = "add_rule") {
                        Box(
                            modifier = animateSettingsItem(
                                Modifier
                                    .padding(horizontal = 16.dp)
                                    .padding(bottom = if (hasAnyRules) 2.dp else 0.dp),
                            ),
                        ) {
                            SettingsPreferenceItem(
                                title = stringResource(R.string.launch_grants_add_rule),
                                summary = stringResource(R.string.launch_grants_add_rule_summary),
                                position = if (hasAnyRules) SettingsCardPosition.Middle
                                    else SettingsCardPosition.Last,
                                icon = {
                                    Icon(
                                        imageVector = Icons.Filled.Add,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                },
                                onClick = onOpenAddRule,
                            )
                        }
                    }
                    if (hasAnyRules) {
                        item(key = "clear_all") {
                            Box(
                                modifier = animateSettingsItem(
                                    Modifier.padding(horizontal = 16.dp),
                                ),
                            ) {
                                SettingsPreferenceItem(
                                    title = stringResource(R.string.launch_grants_clear_all),
                                    summary = stringResource(
                                        R.string.launch_grants_clear_all_summary,
                                        allRows.size,
                                    ),
                                    position = SettingsCardPosition.Last,
                                    icon = {
                                        Icon(
                                            imageVector = Icons.Filled.Delete,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                        )
                                    },
                                    onClick = onRequestClearAll,
                                )
                            }
                        }
                    }

                    if (isEmpty) {
                        item(key = "empty_state") {
                            Box(
                                modifier = animateSettingsItem(
                                    Modifier
                                        .padding(horizontal = 16.dp)
                                        .padding(top = 12.dp),
                                ),
                            ) {
                                SettingsPreferenceItem(
                                    title = stringResource(
                                        if (rows == null) R.string.launch_grants_load_failed
                                        else R.string.launch_grants_empty,
                                    ),
                                    position = SettingsCardPosition.Single,
                                )
                            }
                        }
                    }

                    grouped.forEach { group ->
                        val sourceGroupKey = group.first().sourceGroup
                        val sourceTitle = group.first().source
                        val totalItems = group.size + 1
                        item(key = "section:$sourceGroupKey") {
                            SettingsSectionHeader(
                                title = stringResource(
                                    R.string.permission_group_count,
                                    sourceTitle,
                                    group.size,
                                ),
                                modifier = animateSettingsItem(),
                            )
                        }
                        itemsIndexed(
                            items = group,
                            key = { _, row -> "rule:${row.key}" },
                        ) { index, row ->
                            Box(
                                modifier = animateSettingsItem(
                                    Modifier
                                        .padding(horizontal = 16.dp)
                                        .padding(bottom = 2.dp),
                                ),
                            ) {
                                val isDeny = row.decision == LaunchGrantKey.DECISION_DENY
                                SettingsPreferenceItem(
                                    title = row.target,
                                    summary = row.scope,
                                    position = cardPositionFor(index, totalItems),
                                    icon = row.targetIcon?.let { drawable ->
                                        {
                                            DrawableImage(
                                                drawable = drawable,
                                                contentDescription = null,
                                                size = 36.dp,
                                            )
                                        }
                                    },
                                    trailing = {
                                        Spacer(Modifier.width(8.dp))
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = if (isDeny) {
                                                MaterialTheme.colorScheme.errorContainer
                                            } else {
                                                MaterialTheme.colorScheme.primaryContainer
                                            },
                                        ) {
                                            Text(
                                                text = stringResource(
                                                    if (isDeny) R.string.launch_grants_policy_deny
                                                    else R.string.launch_grants_policy_allow,
                                                ),
                                                style = MaterialTheme.typography.labelMedium,
                                                maxLines = 1,
                                                softWrap = false,
                                                color = if (isDeny) {
                                                    MaterialTheme.colorScheme.onErrorContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onPrimaryContainer
                                                },
                                                modifier = Modifier.padding(
                                                    horizontal = 10.dp,
                                                    vertical = 4.dp,
                                                ),
                                            )
                                        }
                                    },
                                    onClick = { onSelectRule(row) },
                                )
                            }
                        }
                        item(key = "revoke:$sourceGroupKey") {
                            Box(
                                modifier = animateSettingsItem(
                                    Modifier.padding(horizontal = 16.dp),
                                ),
                            ) {
                                SettingsPreferenceItem(
                                    title = stringResource(R.string.launch_grants_revoke_group),
                                    summary = stringResource(
                                        R.string.launch_grants_group_count,
                                        group.size,
                                    ),
                                    position = SettingsCardPosition.Last,
                                    onClick = { onRequestRevokeGroup(group) },
                                )
                            }
                        }
                    }
                }
            }
        }
            }
        }

        if (showPolicyFilterDialog) {
            val options = listOf(
                FILTER_ALL to R.string.launch_grants_filter_all,
                FILTER_ALLOW to R.string.launch_grants_filter_allow,
                FILTER_DENY to R.string.launch_grants_filter_deny,
            )
            AlertDialog(
                onDismissRequest = onDismissPolicyFilter,
                title = {
                    HideNonSystemOverlaysInDialog()
                    Text(stringResource(R.string.launch_grants_policy_filter))
                },
                text = {
                    Column {
                        options.forEach { (value, labelRes) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = policyFilter == value,
                                        onClick = { onSelectPolicyFilter(value) },
                                        role = Role.RadioButton,
                                    )
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = policyFilter == value,
                                    onClick = null,
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = stringResource(labelRes),
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = onDismissPolicyFilter) {
                        Text(stringResource(android.R.string.cancel))
                    }
                },
            )
        }

        if (addRuleStep == AddRuleStep.POLICY) {
            AddRulePolicyDialog(
                selectedSource = addRuleSource,
                selectedTarget = addRuleTarget,
                selectedPolicy = addRulePolicy,
                onSelectPolicy = onSelectAddRulePolicy,
                onBackStep = onBackAddRuleStep,
                onConfirm = onConfirmAddRule,
                onDismiss = onDismissAddRule,
            )
        }

        if (showClearAllDialog) {
            AlertDialog(
                onDismissRequest = onDismissClearAll,
                title = {
                    HideNonSystemOverlaysInDialog()
                    Text(stringResource(R.string.launch_grants_clear_all))
                },
                text = {
                    Text(stringResource(R.string.launch_grants_clear_all_confirm))
                },
                dismissButton = {
                    TextButton(onClick = onDismissClearAll) {
                        Text(stringResource(android.R.string.cancel))
                    }
                },
                confirmButton = {
                    TextButton(onClick = onConfirmClearAll) {
                        Text(stringResource(R.string.launch_grants_clear_all_action))
                    }
                },
            )
        }

        selectedRule?.let { row ->
            val entry = row.entry
            val created = entry.optLong("createdAt")
            val date = remember(created) { DateFormat.getDateTimeInstance().format(Date(created)) }
            val scopeObj = entry.getJSONObject("scope")
            val scopeDetails = remember(row) {
                listOf(
                    row.scope,
                    scopeObj.optString("action"),
                    scopeObj.optString("selectorAction"),
                ).filter { it.isNotEmpty() }.distinct().joinToString("\n")
            }
            val policyLabel = stringResource(
                if (row.decision == LaunchGrantKey.DECISION_DENY) R.string.launch_grants_policy_deny
                else R.string.launch_grants_policy_allow,
            )
            val componentDisplay = scopeObj.optString("component").ifEmpty {
                stringResource(R.string.launch_grants_any_component)
            }
            val message = stringResource(
                R.string.launch_grants_details_v2,
                row.source,
                entry.getString("sourcePackage"),
                row.target,
                entry.getString("targetPackage"),
                policyLabel,
                scopeDetails,
                componentDisplay,
                date,
            )
            AlertDialog(
                onDismissRequest = onDismissRule,
                title = {
                    HideNonSystemOverlaysInDialog()
                    Text(stringResource(R.string.launch_grants_rule_title))
                },
                text = {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        Text(text = message)
                        Spacer(Modifier.height(16.dp))
                        FilledTonalButton(
                            onClick = { onToggleRuleDecision(row) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                stringResource(
                                    if (row.decision == LaunchGrantKey.DECISION_DENY) {
                                        R.string.launch_grants_switch_to_allow
                                    } else {
                                        R.string.launch_grants_switch_to_deny
                                    },
                                ),
                            )
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismissRule) {
                        Text(stringResource(android.R.string.cancel))
                    }
                },
                confirmButton = {
                    TextButton(onClick = { onRevoke(listOf(row)) }) {
                        Text(stringResource(R.string.launch_grants_revoke))
                    }
                },
            )
        }

        revokeGroupTarget?.let { group ->
            AlertDialog(
                onDismissRequest = onDismissRevokeGroup,
                title = {
                    HideNonSystemOverlaysInDialog()
                    Text(stringResource(R.string.launch_grants_revoke_group))
                },
                text = {
                    Text(
                        stringResource(
                            R.string.launch_grants_group_confirm,
                            group.first().source,
                            group.size,
                        ),
                    )
                },
                dismissButton = {
                    TextButton(onClick = onDismissRevokeGroup) {
                        Text(stringResource(android.R.string.cancel))
                    }
                },
                confirmButton = {
                    TextButton(onClick = { onRevoke(group) }) {
                        Text(stringResource(R.string.launch_grants_revoke))
                    }
                },
            )
        }
    }

    @Composable
    private fun AddRulePolicyDialog(
        selectedSource: PickedRuleApp?,
        selectedTarget: PickedRuleApp?,
        selectedPolicy: String,
        onSelectPolicy: (String) -> Unit,
        onBackStep: () -> Unit,
        onConfirm: () -> Unit,
        onDismiss: () -> Unit,
    ) {
        val policies = listOf(
            LaunchGrantKey.DECISION_ALLOW to R.string.launch_grants_policy_allow,
            LaunchGrantKey.DECISION_DENY to R.string.launch_grants_policy_deny,
        )
        AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                HideNonSystemOverlaysInDialog()
                Text(stringResource(R.string.launch_grants_pick_policy))
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(
                            R.string.launch_grants_add_rule_pair_summary,
                            selectedSource?.displayTitle.orEmpty(),
                            selectedTarget?.displayTitle.orEmpty(),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    policies.forEach { (decision, labelRes) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = selectedPolicy == decision,
                                    onClick = { onSelectPolicy(decision) },
                                    role = Role.RadioButton,
                                )
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selectedPolicy == decision,
                                onClick = null,
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = stringResource(labelRes),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = onBackStep) {
                    Text(stringResource(R.string.launch_grants_back_step))
                }
            },
            confirmButton = {
                TextButton(onClick = onConfirm) {
                    Text(stringResource(R.string.launch_grants_save_rule))
                }
            },
        )
    }

    companion object {
        private const val FILTER_ALL = "all"
        private const val FILTER_ALLOW = "allow"
        private const val FILTER_DENY = "deny"
    }
}
