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
package org.avium.permission.ui.selection

import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.IntentSender
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.RemoteCallback
import android.os.SystemClock
import android.os.UserHandle
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.avium.permission.R
import org.avium.permission.store.PermissionPromptControlConfig
import org.avium.permission.store.LaunchGrantProviderClient
import org.avium.permission.ui.clipboard.ClipboardProfileHelper
import org.avium.permission.ui.approval.LaunchGrantText
import org.avium.permission.ui.compose.AviumPermissionTheme
import org.avium.permission.ui.compose.DrawableImage
import org.json.JSONException
import org.json.JSONObject

class AppLaunchApprovalActivity : ComponentActivity() {
    // Keep the one-shot decision and its in-flight response across Activity recreation.
    private class ApprovalRequestViewModel : ViewModel() {
        var initialized = false
        var reply: RemoteCallback? = null
        var replied by mutableStateOf(false)
        var selection = -1
        var approvalAction by mutableIntStateOf(0)
        var result: Bundle? = null
        var activity: AppLaunchApprovalActivity? = null
    }

    private data class CandidateItem(
        val appLabel: String,
        val spaceLabel: String,
        val displayLabel: String,
        val icon: Drawable?,
        val remembered: Boolean,
    )

    private lateinit var request: ApprovalRequestViewModel
    private val replied: Boolean get() = ::request.isInitialized && request.replied
    private val mainHandler = Handler(Looper.getMainLooper())
    private val expiryCallback = Runnable { expireRequestIfNeeded() }
    private val finishCallback = Runnable { finishApproval() }
    private val expiresAt: Long
        get() = intent.getLongExtra("expiresAtElapsedRealtime", Long.MAX_VALUE)

    private fun finishApproval() {
        if (isFinishing || isDestroyed) return
        if (isTaskRoot) finishAndRemoveTask() else finish()
    }

    private fun expireRequestIfNeeded(): Boolean {
        if (SystemClock.elapsedRealtime() < expiresAt) return false
        if (!isFinishing && !isDestroyed) {
            if (::request.isInitialized) request.result = null
            Toast.makeText(this, R.string.app_launch_expired, Toast.LENGTH_LONG).show()
            if (!replied) respond(-1, ACTION_DENY, animateExit = false, dismissed = true) else finishApproval()
        }
        return true
    }

    private val availabilityReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val user = intent.getParcelableExtra(Intent.EXTRA_USER, UserHandle::class.java)
                ?: return
            val candidates = this@AppLaunchApprovalActivity.intent.getIntArrayExtra("spaceUserIds")
                ?: return
            val selectedUser = candidates.getOrNull(request.selection)
            if (user.identifier == selectedUser ||
                (selectedUser == null && candidates.contains(user.identifier))
            ) {
                respond(-1, ACTION_DENY, animateExit = false, dismissed = true)
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val obscured = MotionEvent.FLAG_WINDOW_IS_OBSCURED or
            MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
        if (ev.actionMasked != MotionEvent.ACTION_CANCEL && (ev.flags and obscured) != 0) {
            val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
            try {
                super.dispatchTouchEvent(cancel)
            } finally {
                cancel.recycle()
            }
            return false
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onStart() {
        super.onStart()
        request.activity = this
        registerReceiver(
            availabilityReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_PROFILE_UNAVAILABLE)
                addAction(Intent.ACTION_PROFILE_INACCESSIBLE)
                addAction(Intent.ACTION_PROFILE_REMOVED)
            },
            RECEIVER_EXPORTED,
        )
        if (expireRequestIfNeeded()) return
        // Older framework versions do not supply a deadline. Keep their existing behavior.
        if (expiresAt != Long.MAX_VALUE) {
            mainHandler.postDelayed(
                expiryCallback,
                (expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L),
            )
        }
        deliverResponse()
    }

    override fun onStop() {
        mainHandler.removeCallbacks(expiryCallback)
        mainHandler.removeCallbacks(finishCallback)
        unregisterReceiver(availabilityReceiver)
        if (request.activity === this) request.activity = null
        if (!isChangingConfigurations && !replied) respond(-1, ACTION_DENY, animateExit = false, dismissed = true)
        super.onStop()
    }

    private fun appIcon(packageName: String?, userId: Int?): Drawable? {
        if (packageName.isNullOrEmpty()) return null
        return try {
            val handle = if (userId == null || userId < 0) null else UserHandle.of(userId)
            val targetContext = if (handle == null) this else createContextAsUser(handle, 0)
            val base = targetContext.packageManager.getApplicationIcon(packageName)
            if (handle == null) base else packageManager.getUserBadgedIcon(base, handle)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private fun targetIcon(selection: Int): Drawable? {
        val packageName = intent.getStringArrayExtra("targetPackages")?.getOrNull(selection)
            ?: intent.getStringExtra("targetPackage")
        val userId = intent.getIntArrayExtra("spaceUserIds")?.getOrNull(selection)
        return appIcon(packageName, userId)
    }

    private fun sourceIcon(): Drawable? {
        val packageName = intent.getStringExtra("sourcePackage") ?: return null
        val userId = intent.getIntExtra("sourceUser", UserHandle.myUserId())
        return appIcon(packageName, userId)
    }

    private fun spaceLabelFor(spaceCode: Int?): String {
        val resId = when (spaceCode) {
            1 -> R.string.profile_clone
            2 -> R.string.profile_private
            3 -> R.string.profile_work
            else -> R.string.profile_main
        }
        return getString(resId)
    }

    private fun buildPromptTitle(source: String, destination: String): AnnotatedString {
        val raw = getString(R.string.app_launch_request, source, destination)
        return buildAnnotatedString {
            append(raw)
            if (source.isNotEmpty()) {
                val start = raw.indexOf(source)
                if (start >= 0) {
                    addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, start + source.length)
                }
            }
            if (destination.isNotEmpty()) {
                val searchFrom = if (source.isNotEmpty()) {
                    (raw.indexOf(source).takeIf { it >= 0 } ?: 0) + source.length
                } else {
                    0
                }
                val start = raw.indexOf(destination, startIndex = searchFrom)
                if (start >= 0) {
                    addStyle(
                        SpanStyle(fontWeight = FontWeight.Bold),
                        start,
                        start + destination.length,
                    )
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(BACKDROP_DIM_AMOUNT)
        request = ViewModelProvider(
            this,
            object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    @Suppress("UNCHECKED_CAST")
                    return ApprovalRequestViewModel() as T
                }
            },
        )[ApprovalRequestViewModel::class.java]
        val recreatedWithoutRetainedState = !request.initialized
        if (!request.initialized) {
            request.initialized = true
            request.reply = intent.getParcelableExtra("callback", RemoteCallback::class.java)
            request.selection = savedInstanceState?.getInt("selection", -1) ?: -1
        }
        window.addSystemFlags(WindowManager.LayoutParams.SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS)
        window.decorView.filterTouchesWhenObscured = true

        val rawLabels = intent.getStringArrayExtra("labels")?.copyOf()
        if (request.reply == null || rawLabels.isNullOrEmpty() ||
            (recreatedWithoutRetainedState && savedInstanceState?.getBoolean("replied", false) == true)
        ) {
            finishApproval()
            return
        }
        if (expireRequestIfNeeded()) return

        val spaces = intent.getIntArrayExtra("spaces")
        val remembered = intent.getBooleanArrayExtra("remembered")
        val candidates = rawLabels.indices.map { index ->
            val spaceLabel = spaceLabelFor(spaces?.getOrNull(index))
            val appLabel = rawLabels[index]
            CandidateItem(
                appLabel = appLabel,
                spaceLabel = spaceLabel,
                displayLabel = "$spaceLabel · $appLabel",
                icon = targetIcon(index),
                remembered = remembered?.getOrNull(index) == true,
            )
        }

        if (!replied && request.approvalAction != ACTION_DENY && candidates.size == 1) {
            request.selection = 0
            respond(0, request.approvalAction)
        }

        val promptLevel = PermissionPromptControlConfig.getLaunchPromptLevel(this)
        val allowAlwaysEnabled = promptLevel >= PermissionPromptControlConfig.LEVEL_STANDARD
        val alwaysDenyEnabled = promptLevel >= PermissionPromptControlConfig.LEVEL_FULL

        val single = candidates.size == 1
        val sourceName = intent.getCharSequenceExtra("source")?.toString()
            ?.takeIf { it.isNotBlank() }
            ?: intent.getStringExtra("sourcePackage").orEmpty()
        val destinationForTitle = if (single) {
            candidates[0].appLabel
        } else {
            val distinctApps = candidates.map { it.appLabel }.distinct()
            if (distinctApps.size == 1) distinctApps[0]
            else getString(R.string.app_launch_another_app)
        }
        val titleText = buildPromptTitle(sourceName, destinationForTitle)
        val singleTargetSpaceCode = if (single) spaces?.getOrNull(0) ?: 0 else 0
        val destinationText = if (single) {
            if (singleTargetSpaceCode != 0) candidates[0].spaceLabel else null
        } else {
            getString(
                if (allowAlwaysEnabled) {
                    R.string.app_launch_choose_after_approval
                } else {
                    R.string.app_launch_choose_after_approval_minimal
                },
            )
        }
        val scopeText = if (!allowAlwaysEnabled && !alwaysDenyEnabled) {
            null
        } else {
            intent.getStringExtra("grantScope")?.let { raw ->
                try {
                    val scopeObj = JSONObject(raw)
                    val scopeResId = if (alwaysDenyEnabled) {
                        R.string.launch_grants_approval_scope
                    } else {
                        R.string.launch_grants_approval_scope_allow_only
                    }
                    getString(
                        scopeResId,
                        LaunchGrantText.scope(this, scopeObj),
                    )
                } catch (_: JSONException) {
                    null
                }
            }
        }
        val animateEntrance = savedInstanceState == null && !replied

        setContent {
            AviumPermissionTheme {
                AppLaunchApprovalOverlay(
                    animateEntrance = animateEntrance,
                    replied = request.replied,
                    approvalAction = request.approvalAction,
                    candidates = candidates,
                    isSingleCandidate = single,
                    titleText = titleText,
                    destinationText = destinationText,
                    scopeText = scopeText,
                    showAllowAlways = allowAlwaysEnabled,
                    showAlwaysDeny = alwaysDenyEnabled,
                    onDeny = { respond(-1, ACTION_DENY, animateExit = true) },
                    onAlwaysDeny = {
                        if (replied || request.approvalAction != ACTION_DENY) return@AppLaunchApprovalOverlay
                        val choice = if (candidates.size == 1) 0 else -1
                        request.selection = choice
                        respond(choice, ACTION_ALWAYS_DENY, animateExit = false)
                    },
                    onApprove = { action ->
                        if (replied || request.approvalAction != ACTION_DENY) return@AppLaunchApprovalOverlay
                        // Retain approval across rotation, but do not authorize any sender
                        // until the user has also chosen the concrete application and space.
                        request.approvalAction = action
                        if (candidates.size == 1) {
                            request.selection = 0
                            respond(0, action)
                        }
                    },
                    onSelectDestination = { choice ->
                        if (replied || request.approvalAction == ACTION_DENY) return@AppLaunchApprovalOverlay
                        request.selection = choice
                        respond(choice, request.approvalAction)
                    },
                )
            }
        }
    }

    private fun respond(
        choice: Int,
        action: Int,
        animateExit: Boolean = false,
        dismissed: Boolean = false,
    ) {
        if (!::request.isInitialized || replied ||
            (action != ACTION_DENY && expireRequestIfNeeded())
        ) return
        request.replied = true
        logDecisionAsync(choice, action, dismissed)
        // Capture only retained state. A callback must never launch through a destroyed Activity.
        val pending = request
        pending.reply?.sendResult(
            Bundle().apply {
                putInt("choice", choice)
                putInt("action", action)
                putParcelable(
                    "response",
                    RemoteCallback(
                        { result ->
                            pending.result = (result ?: Bundle()).apply { putInt("action", action) }
                            pending.activity?.deliverResponse()
                        },
                        Handler(mainLooper),
                    ),
                )
            },
        )
        if (action == ACTION_DENY) {
            if (animateExit && !isFinishing && !isDestroyed && ValueAnimator.areAnimatorsEnabled()) {
                window.setDimAmount(0f)
                mainHandler.postDelayed(finishCallback, DISMISS_ANIMATION_MS)
            } else {
                finishApproval()
            }
        }
    }

    private fun logDecisionAsync(choice: Int, action: Int, dismissed: Boolean) {
        val decision = when (action) {
            ACTION_ALLOW_ONCE -> "allow_once"
            ACTION_ALLOW_ALWAYS -> "allow_always"
            ACTION_ALWAYS_DENY -> "deny_always"
            else -> if (dismissed) "dismiss" else "deny_once"
        }
        val callerPkg = intent.getStringExtra("sourcePackage").orEmpty()
        val callerUser = intent.getIntExtra("sourceUser", UserHandle.myUserId())
        val targetPackages = intent.getStringArrayExtra("targetPackages")
        val targetPkg = (if (choice >= 0) targetPackages?.getOrNull(choice) else targetPackages?.firstOrNull())
            ?: intent.getStringExtra("targetPackage").orEmpty()
        val spaceUserIds = intent.getIntArrayExtra("spaceUserIds")
        val targetUser = (if (choice >= 0) spaceUserIds?.getOrNull(choice) else spaceUserIds?.firstOrNull())
            ?: callerUser
        val targetAction = intent.getParcelableExtra("targetIntent", Intent::class.java)?.action
            ?: intent.getStringExtra("targetAction")
            ?: intent.getStringExtra("grantScope")?.let { raw ->
                try {
                    JSONObject(raw).optString("action", "")
                } catch (_: JSONException) {
                    ""
                }
            }.orEmpty()
        val appContext = applicationContext
        val timestamp = System.currentTimeMillis()
        Thread {
            val ownerId = ClipboardProfileHelper.ownerUserId(appContext)
            LaunchGrantProviderClient.logEvent(
                context = appContext,
                userId = ownerId,
                callerPackage = callerPkg,
                callerUserId = callerUser,
                targetPackage = targetPkg,
                targetUserId = targetUser,
                decision = decision,
                source = "dialog",
                action = targetAction,
                timestamp = timestamp,
            )
        }.start()
    }

    private fun deliverResponse() {
        if (isFinishing || isDestroyed || expireRequestIfNeeded()) return
        val result = request.result ?: return
        request.result = null
        val action = result.getInt("action", ACTION_DENY)
        if (action == ACTION_ALWAYS_DENY) {
            if (!result.getBoolean("persisted", false)) {
                Toast.makeText(this, R.string.app_launch_deny_save_failed, Toast.LENGTH_LONG).show()
            }
            finishApproval()
            return
        }
        val sender = result.getParcelable("sender", IntentSender::class.java)
        if (sender != null) {
            if (action == ACTION_ALLOW_ALWAYS && !result.getBoolean("persisted", false)) {
                Toast.makeText(this, R.string.app_launch_save_failed, Toast.LENGTH_LONG).show()
            }
            try {
                startIntentSenderForResult(
                    sender,
                    -1,
                    null,
                    Intent.FLAG_ACTIVITY_FORWARD_RESULT,
                    Intent.FLAG_ACTIVITY_FORWARD_RESULT,
                    0,
                    ActivityOptions.makeBasic().apply {
                        setPendingIntentBackgroundActivityStartMode(
                            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                        )
                    }.toBundle(),
                )
            } catch (_: IntentSender.SendIntentException) {
                Toast.makeText(this, R.string.cannot_launch_app, Toast.LENGTH_SHORT).show()
            }
        } else if (action != ACTION_DENY) {
            Toast.makeText(this, R.string.app_launch_expired, Toast.LENGTH_LONG).show()
        }
        finishApproval()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::request.isInitialized) {
            outState.putInt("selection", request.selection)
            outState.putBoolean("replied", replied)
        }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(expiryCallback)
        mainHandler.removeCallbacks(finishCallback)
        if (!isChangingConfigurations && !replied) respond(-1, ACTION_DENY, animateExit = false, dismissed = true)
        if (::request.isInitialized && request.activity === this) request.activity = null
        super.onDestroy()
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun AppLaunchApprovalOverlay(
        animateEntrance: Boolean,
        replied: Boolean,
        approvalAction: Int,
        candidates: List<CandidateItem>,
        isSingleCandidate: Boolean,
        titleText: AnnotatedString,
        destinationText: String?,
        scopeText: String?,
        showAllowAlways: Boolean,
        showAlwaysDeny: Boolean,
        onDeny: () -> Unit,
        onAlwaysDeny: () -> Unit,
        onApprove: (Int) -> Unit,
        onSelectDestination: (Int) -> Unit,
    ) {
        val visibleState = remember {
            MutableTransitionState(initialState = !animateEntrance && !replied).apply {
                targetState = !replied
            }
        }
        SideEffect {
            visibleState.targetState = !replied
        }
        val fastEffects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        val fastSpatialFloat = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
        val defaultSpatialFloat = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
        val defaultSpatialOffset = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
        val transition = rememberTransition(visibleState, label = "approvalVisibility")
        val backScope = rememberCoroutineScope()
        val backProgress = remember { Animatable(0f) }
        var backSwipeEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
        val maxBackShiftPx = with(LocalDensity.current) { 18.dp.toPx() }

        PredictiveBackHandler(enabled = !replied) { progressFlow: Flow<BackEventCompat> ->
            try {
                progressFlow.collect { event ->
                    val p = event.progress.coerceIn(0f, 1f)
                    backSwipeEdge = event.swipeEdge
                    backProgress.snapTo(p)
                    if (!isDestroyed) {
                        window.setDimAmount(BACKDROP_DIM_AMOUNT * (1f - p * 0.45f))
                    }
                }
                onDeny()
            } catch (_: CancellationException) {
                backScope.launch {
                    backProgress.animateTo(0f, animationSpec = fastSpatialFloat) {
                        if (!isDestroyed && !this@AppLaunchApprovalActivity.replied) {
                            window.setDimAmount(BACKDROP_DIM_AMOUNT * (1f - value * 0.45f))
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    enabled = !replied,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDeny,
                )
                .safeDrawingPadding(),
            contentAlignment = Alignment.Center,
        ) {
            transition.AnimatedVisibility(
                visible = { it },
                enter = fadeIn(fastEffects) +
                    scaleIn(initialScale = 0.92f, animationSpec = defaultSpatialFloat) +
                    slideInVertically(animationSpec = defaultSpatialOffset) { it / 24 },
                exit = fadeOut(fastEffects) +
                    scaleOut(targetScale = 0.94f, animationSpec = fastSpatialFloat),
            ) {
                // Matches AOSP PermissionController's PermissionGrantDialogMaterial3 surface.
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    tonalElevation = 6.dp,
                    shadowElevation = 12.dp,
                    modifier = Modifier
                        .graphicsLayer {
                            val p = backProgress.value
                            val shiftSign = if (backSwipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
                            val scale = 1f - p * 0.08f
                            scaleX = scale
                            scaleY = scale
                            alpha = 1f - p * 0.25f
                            translationX = shiftSign * p * maxBackShiftPx
                        }
                        .padding(horizontal = 24.dp, vertical = 24.dp)
                        .widthIn(min = 280.dp, max = 380.dp)
                        .fillMaxWidth()
                        .animateContentSize(
                            animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                ) {
                    AnimatedContent(
                        targetState = approvalAction == ACTION_DENY,
                        transitionSpec = {
                            (fadeIn(fastEffects) + slideInHorizontally(defaultSpatialOffset) { it / 6 }) togetherWith
                                (fadeOut(fastEffects) + slideOutHorizontally(defaultSpatialOffset) { -it / 6 })
                        },
                        label = "approvalStepTransition",
                    ) { isPromptStep ->
                        if (isPromptStep) {
                            ApprovalPromptContent(
                                isSingleCandidate = isSingleCandidate,
                                titleText = titleText,
                                destinationText = destinationText,
                                scopeText = scopeText,
                                showAllowAlways = showAllowAlways,
                                showAlwaysDeny = showAlwaysDeny,
                                onAllowOnce = { onApprove(ACTION_ALLOW_ONCE) },
                                onAllowAlways = { onApprove(ACTION_ALLOW_ALWAYS) },
                                onDeny = onDeny,
                                onAlwaysDeny = onAlwaysDeny,
                            )
                        } else {
                            DestinationChooserContent(
                                candidates = candidates,
                                onSelect = onSelectDestination,
                                onDeny = onDeny,
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * Styled after AOSP PermissionController's grant_permissions_expressive.xml:
     * centered 32dp primary-tinted icon, centered HeadlineSmall prompt with bold app names,
     * optional outlined rationale card, and full-width vertically stacked pill action buttons.
     */
    @Composable
    private fun ApprovalPromptContent(
        isSingleCandidate: Boolean,
        titleText: AnnotatedString,
        destinationText: String?,
        scopeText: String?,
        showAllowAlways: Boolean,
        showAlwaysDeny: Boolean,
        onAllowOnce: () -> Unit,
        onAllowAlways: () -> Unit,
        onDeny: () -> Unit,
        onAlwaysDeny: () -> Unit,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // PermissionGrantContent (24dp padding matching AOSP PermissionController)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_shield_exclamation_outline_24dp),
                    contentDescription = null,
                    modifier = Modifier.size(32.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = titleText,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { heading() },
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (!destinationText.isNullOrBlank()) {
                    Spacer(Modifier.height(10.dp))
                    if (isSingleCandidate) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                text = destinationText,
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            )
                        }
                    } else {
                        Text(
                            text = destinationText,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // PermissionGrantPermissionRationaleContent (16dp outlined box matching AOSP)
            if (scopeText != null) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                        .padding(bottom = 18.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_shield_exclamation_outline_24dp),
                            contentDescription = null,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = scopeText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // PermissionGrantButtonListExpressive: full-width equal-weight pill buttons
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 24.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PermissionGrantActionButton(
                    text = stringResource(R.string.app_launch_allow_once),
                    onClick = onAllowOnce,
                )
                if (showAllowAlways) {
                    PermissionGrantActionButton(
                        text = stringResource(R.string.app_launch_allow_always),
                        onClick = onAllowAlways,
                    )
                }
                PermissionGrantActionButton(
                    text = stringResource(R.string.app_launch_deny),
                    onClick = onDeny,
                )
                if (showAlwaysDeny) {
                    PermissionGrantActionButton(
                        text = stringResource(R.string.app_launch_deny_always),
                        onClick = onAlwaysDeny,
                    )
                }
            }
        }
    }

    @Composable
    private fun PermissionGrantActionButton(
        text: String,
        onClick: () -> Unit,
    ) {
        Button(
            onClick = onClick,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 46.dp),
        ) {
            Text(
                text = text,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    @Composable
    private fun DestinationChooserContent(
        candidates: List<CandidateItem>,
        onSelect: (Int) -> Unit,
        onDeny: () -> Unit,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 24.dp, bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_shield_exclamation_outline_24dp),
                contentDescription = null,
                modifier = Modifier.size(32.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.app_launch_choose_app),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 16.dp)
                    .semantics { heading() },
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                candidates.forEachIndexed { index, candidate ->
                    val shape = when {
                        candidates.size == 1 -> RoundedCornerShape(18.dp)
                        index == 0 -> RoundedCornerShape(
                            topStart = 18.dp,
                            topEnd = 18.dp,
                            bottomStart = 4.dp,
                            bottomEnd = 4.dp,
                        )
                        index == candidates.lastIndex -> RoundedCornerShape(
                            topStart = 4.dp,
                            topEnd = 4.dp,
                            bottomStart = 18.dp,
                            bottomEnd = 18.dp,
                        )
                        else -> RoundedCornerShape(4.dp)
                    }
                    Surface(
                        shape = shape,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .clickable { onSelect(index) },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 56.dp)
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (candidate.icon != null) {
                                DrawableImage(
                                    drawable = candidate.icon,
                                    contentDescription = null,
                                    size = 36.dp,
                                )
                                Spacer(Modifier.width(12.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = candidate.appLabel,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (candidate.remembered) {
                                        "${candidate.spaceLabel} · ${stringResource(R.string.launch_grants_policy_allow)}"
                                    } else {
                                        candidate.spaceLabel
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
            ) {
                PermissionGrantActionButton(
                    text = stringResource(R.string.app_launch_deny),
                    onClick = onDeny,
                )
            }
        }
    }

    companion object {
        private const val ACTION_DENY = 0
        private const val ACTION_ALLOW_ONCE = 1
        private const val ACTION_ALLOW_ALWAYS = 2
        private const val ACTION_ALWAYS_DENY = 3
        private const val BACKDROP_DIM_AMOUNT = 0.6f
        private const val DISMISS_ANIMATION_MS = 140L
    }
}
