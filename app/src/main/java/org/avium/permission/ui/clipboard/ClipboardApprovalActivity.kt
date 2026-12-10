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

import android.animation.ValueAnimator
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.avium.app.ClipboardAccessManager
import org.avium.permission.R
import org.avium.permission.store.PermissionPromptControlConfig
import org.avium.permission.ui.compose.AviumPermissionTheme
import org.avium.permission.ui.compose.DrawableImage
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * AOSP PermissionController-style expressive permission dialog for independent
 * clipboard read and write requests.
 */
class ClipboardApprovalActivity : ComponentActivity() {

    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val finishCallback = Runnable { finishApproval() }

    private var targetPackage: String = ""
    private var targetUserId: Int = UserHandle.myUserId()
    private var targetOp: Int = ClipboardAccessManager.OP_READ
    private var tempDurationMinutes: Int = ClipboardAccessManager.DEFAULT_TEMP_DURATION_MINUTES
    private var decided by mutableStateOf(false)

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
        window.addSystemFlags(WindowManager.LayoutParams.SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS)
        window.decorView.filterTouchesWhenObscured = true

        targetPackage = intent.getStringExtra(ClipboardAccessManager.EXTRA_PACKAGE_NAME).orEmpty()
        targetUserId = intent.getIntExtra(ClipboardAccessManager.EXTRA_USER_ID, UserHandle.myUserId())
        targetOp = intent.getIntExtra(ClipboardAccessManager.EXTRA_OP, 0)
        tempDurationMinutes = intent.getIntExtra(
            ClipboardAccessManager.EXTRA_TEMP_MINUTES,
            ClipboardAccessManager.DEFAULT_TEMP_DURATION_MINUTES,
        ).coerceIn(
            ClipboardAccessManager.MIN_TEMP_DURATION_MINUTES,
            ClipboardAccessManager.MAX_TEMP_DURATION_MINUTES,
        )

        if (targetPackage.isBlank() ||
            (targetOp != ClipboardAccessManager.OP_READ && targetOp != ClipboardAccessManager.OP_WRITE)
        ) {
            finishApproval()
            return
        }

        val (appLabel, appIcon) = resolveAppInfo(targetPackage, targetUserId)
        val titleText = buildPromptTitle(appLabel, targetOp)
        val descriptionText = getString(
            if (targetOp == ClipboardAccessManager.OP_READ) {
                R.string.clipboard_prompt_read_desc
            } else {
                R.string.clipboard_prompt_write_desc
            },
        )
        val animateEntrance = savedInstanceState == null
        val promptLevel = PermissionPromptControlConfig.getClipboardPromptLevel(this)

        setContent {
            AviumPermissionTheme {
                ClipboardApprovalDialog(
                    animateEntrance = animateEntrance,
                    dismissing = decided,
                    op = targetOp,
                    appLabel = appLabel,
                    appIcon = appIcon,
                    titleText = titleText,
                    descriptionText = descriptionText,
                    tempDurationMinutes = tempDurationMinutes,
                    promptLevel = promptLevel,
                    onSelectPolicy = { mode -> applyDecision(mode) },
                    onDismiss = { dismissWithoutGrant() },
                )
            }
        }
    }

    override fun onStop() {
        mainHandler.removeCallbacks(finishCallback)
        if (!isChangingConfigurations && !decided) {
            dismissWithoutGrant(animateExit = false)
        }
        super.onStop()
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

    private fun resolveAppInfo(packageName: String, userId: Int): Pair<String, Drawable?> {
        return try {
            val handle = UserHandle.of(userId)
            val userContext = createContextAsUser(handle, 0)
            val pm = userContext.packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            val label = pm.getApplicationLabel(info).toString().ifBlank { packageName }
            val rawIcon = pm.getApplicationIcon(info)
            val badgedIcon = packageManager.getUserBadgedIcon(rawIcon, handle)
            label to badgedIcon
        } catch (_: PackageManager.NameNotFoundException) {
            packageName to null
        } catch (_: RuntimeException) {
            packageName to null
        }
    }

    private fun buildPromptTitle(appLabel: String, op: Int): AnnotatedString {
        val resId = if (op == ClipboardAccessManager.OP_READ) {
            R.string.clipboard_prompt_read_title
        } else {
            R.string.clipboard_prompt_write_title
        }
        val raw = getString(resId, appLabel)
        return buildAnnotatedString {
            append(raw)
            if (appLabel.isNotEmpty()) {
                val start = raw.indexOf(appLabel)
                if (start >= 0) {
                    addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, start + appLabel.length)
                }
            }
        }
    }

    private fun applyDecision(mode: Int) {
        if (decided) return
        decided = true
        val appContext = applicationContext
        val pkg = targetPackage
        val op = targetOp
        val userId = targetUserId
        val duration = if (mode == ClipboardAccessManager.MODE_ALLOW_TEMPORARY) {
            tempDurationMinutes.toLong()
        } else {
            0L
        }
        runOnWorker {
            val saved = try {
                val manager = appContext.getSystemService(ClipboardAccessManager::class.java)
                manager?.setPolicy(pkg, op, mode, duration, userId) == true
            } catch (_: RuntimeException) {
                false
            }
            if (!saved) {
                mainHandler.post {
                    Toast.makeText(appContext, R.string.clipboard_save_failed, Toast.LENGTH_SHORT)
                        .show()
                }
            }
        }
        animateDismissAndFinish()
    }

    private fun dismissWithoutGrant(animateExit: Boolean = true) {
        if (decided) return
        decided = true
        val appContext = applicationContext
        val pkg = targetPackage
        val op = targetOp
        val userId = targetUserId
        runOnWorker {
            try {
                appContext.getSystemService(ClipboardAccessManager::class.java)
                    ?.reportPromptDismissed(pkg, op, userId)
            } catch (_: RuntimeException) {
            }
        }
        if (animateExit) {
            animateDismissAndFinish()
        } else {
            finishApproval()
        }
    }

    private fun animateDismissAndFinish() {
        val currentDim = window.attributes.dimAmount
        ValueAnimator.ofFloat(currentDim, 0f).apply {
            duration = DISMISS_ANIMATION_MS
            addUpdateListener { anim ->
                if (!isDestroyed) {
                    window.setDimAmount(anim.animatedValue as Float)
                }
            }
            start()
        }
        mainHandler.removeCallbacks(finishCallback)
        mainHandler.postDelayed(finishCallback, DISMISS_ANIMATION_MS)
    }

    private fun finishApproval() {
        if (isFinishing || isDestroyed) return
        if (isTaskRoot) finishAndRemoveTask() else finish()
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun ClipboardApprovalDialog(
        animateEntrance: Boolean,
        dismissing: Boolean,
        op: Int,
        appLabel: String,
        appIcon: Drawable?,
        titleText: AnnotatedString,
        descriptionText: String,
        tempDurationMinutes: Int,
        promptLevel: Int,
        onSelectPolicy: (Int) -> Unit,
        onDismiss: () -> Unit,
    ) {
        val view = LocalView.current
        val visibleState = remember {
            MutableTransitionState(initialState = !animateEntrance && !dismissing).apply {
                targetState = !dismissing
            }
        }
        SideEffect {
            visibleState.targetState = !dismissing
        }
        val fastEffects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        val fastSpatialFloat = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
        val defaultSpatialFloat = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
        val defaultSpatialOffset = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
        val transition = rememberTransition(visibleState, label = "clipboardApprovalVisibility")
        val backScope = rememberCoroutineScope()
        val backProgress = remember { Animatable(0f) }
        var backSwipeEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
        val maxBackShiftPx = with(LocalDensity.current) { 18.dp.toPx() }

        PredictiveBackHandler(enabled = !dismissing) { progressFlow: Flow<BackEventCompat> ->
            try {
                progressFlow.collect { event ->
                    val p = event.progress.coerceIn(0f, 1f)
                    backSwipeEdge = event.swipeEdge
                    backProgress.snapTo(p)
                    if (!isDestroyed) {
                        window.setDimAmount(BACKDROP_DIM_AMOUNT * (1f - p * 0.45f))
                    }
                }
                onDismiss()
            } catch (_: CancellationException) {
                backScope.launch {
                    backProgress.animateTo(0f, animationSpec = fastSpatialFloat) {
                        if (!isDestroyed && !decided) {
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
                    enabled = !dismissing,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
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
                val p = backProgress.value
                val shiftSign = if (backSwipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    tonalElevation = 6.dp,
                    shadowElevation = 12.dp,
                    modifier = Modifier
                        .graphicsLayer {
                            val scale = 1f - p * 0.08f
                            scaleX = scale
                            scaleY = scale
                            alpha = 1f - p * 0.25f
                            translationX = shiftSign * p * maxBackShiftPx
                        }
                        .padding(horizontal = 24.dp, vertical = 24.dp)
                        .widthIn(min = 280.dp, max = 380.dp)
                        .fillMaxWidth()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_clipboard_24dp),
                                contentDescription = null,
                                modifier = Modifier.size(32.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.height(8.dp))
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.primaryContainer,
                            ) {
                                Text(
                                    text = stringResource(
                                        if (op == ClipboardAccessManager.OP_READ) {
                                            R.string.clipboard_prompt_badge_read
                                        } else {
                                            R.string.clipboard_prompt_badge_write
                                        },
                                    ),
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = titleText,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics { heading() },
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.height(12.dp))
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (appIcon != null) {
                                        DrawableImage(
                                            drawable = appIcon,
                                            contentDescription = null,
                                            size = 22.dp,
                                        )
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    Text(
                                        text = appLabel,
                                        textAlign = TextAlign.Center,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = descriptionText,
                                modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        // AOSP PermissionController Expressive stacked grouped buttons
                        val options = buildList {
                            if (promptLevel >= PermissionPromptControlConfig.LEVEL_FULL) {
                                add(
                                    ClipboardAccessManager.MODE_ALLOW_ALWAYS to
                                        stringResource(R.string.clipboard_policy_allow_always),
                                )
                            }
                            add(
                                ClipboardAccessManager.MODE_ALLOW_FOREGROUND to
                                    stringResource(R.string.clipboard_policy_allow_foreground),
                            )
                            if (promptLevel >= PermissionPromptControlConfig.LEVEL_STANDARD) {
                                add(
                                    ClipboardAccessManager.MODE_ALLOW_TEMPORARY to
                                        stringResource(
                                            R.string.clipboard_policy_allow_temporary_minutes,
                                            tempDurationMinutes,
                                        ),
                                )
                            }
                            add(
                                ClipboardAccessManager.MODE_DENY_ONCE to
                                    stringResource(R.string.clipboard_policy_deny_once),
                            )
                            if (promptLevel >= PermissionPromptControlConfig.LEVEL_FULL) {
                                add(
                                    ClipboardAccessManager.MODE_DENY_ALWAYS to
                                        stringResource(R.string.clipboard_policy_deny_always),
                                )
                            }
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            options.forEachIndexed { index, (mode, label) ->
                                val shape = when (index) {
                                    0 -> RoundedCornerShape(
                                        topStart = 24.dp,
                                        topEnd = 24.dp,
                                        bottomStart = 4.dp,
                                        bottomEnd = 4.dp,
                                    )
                                    options.lastIndex -> RoundedCornerShape(
                                        topStart = 4.dp,
                                        topEnd = 4.dp,
                                        bottomStart = 24.dp,
                                        bottomEnd = 24.dp,
                                    )
                                    else -> RoundedCornerShape(4.dp)
                                }
                                FilledTonalButton(
                                    onClick = {
                                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                        onSelectPolicy(mode)
                                    },
                                    shape = shape,
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    ),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 50.dp),
                                ) {
                                    Text(
                                        text = label,
                                        textAlign = TextAlign.Center,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val BACKDROP_DIM_AMOUNT = 0.6f
        private const val DISMISS_ANIMATION_MS = 140L
    }
}
