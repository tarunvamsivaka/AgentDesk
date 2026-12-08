package com.agentdesk.app.service

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.agentdesk.agent.action.ActionPromptBuilder
import com.agentdesk.core.common.agent.ActionTraceBus
import com.agentdesk.core.common.agent.AgentStepState
import com.agentdesk.core.common.agent.AgentTaskTrace
import com.agentdesk.core.common.model.RamCapabilityTier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Lightweight, lifecycle-safe floating pill controller using `TYPE_ACCESSIBILITY_OVERLAY`
 * inside [AgentDeskAccessibilityService] — requires ZERO `SYSTEM_ALERT_WINDOW` permission.
 */
class ActionOverlayController(
    private val context: Context,
    private val traceBus: ActionTraceBus
) {
    private val windowManager: WindowManager? =
        context.getSystemService(WindowManager::class.java)

    private var scope: CoroutineScope? = null
    private var collectJob: Job? = null
    private var dismissJob: Job? = null
    private var overlayView: LinearLayout? = null

    fun start() {
        if (collectJob != null) return
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = newScope
        collectJob = newScope.launch {
            traceBus.activeTrace.collect { trace ->
                renderTrace(trace)
            }
        }
    }

    fun destroy() {
        dismissJob?.cancel()
        dismissJob = null
        collectJob?.cancel()
        collectJob = null
        scope?.cancel()
        scope = null
        detachOverlay()
    }

    private fun renderTrace(trace: AgentTaskTrace?) {
        if (trace == null) {
            detachOverlay()
            return
        }
        dismissJob?.cancel()
        dismissJob = null

        val isTerminal = trace.currentState in TERMINAL_STATES
        val root = ensureOverlayAttached() ?: return
        root.removeAllViews()

        val dp = { v: Int ->
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                v.toFloat(),
                context.resources.displayMetrics
            ).toInt()
        }

        // Top row: RAM badge + step progress + STOP button
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val ramBadge = TextView(context).apply {
            text = shortRamBadge(traceBus.activeRamTier)
            setTextColor(Color.parseColor("#22C55E"))
            textSize = 11f
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = dp(8).toFloat()
            }
        }
        topRow.addView(ramBadge)

        val maxSteps = minOf(
            traceBus.activeRamProfile.maxUiSteps,
            traceBus.activeRamProfile.maxStepsPerTask
        ).coerceAtLeast(1)
        val lastStep = trace.steps.lastOrNull()
        val actionDesc = when {
            trace.currentState == AgentStepState.COMPLETED -> "Completed"
            trace.currentState == AgentStepState.FAILED -> lastStep?.outcome?.take(36) ?: "Failed"
            trace.currentState == AgentStepState.STOPPED -> "Stopped"
            lastStep?.action != null -> ActionPromptBuilder.formatActionShort(lastStep.action)
            else -> trace.currentState.name
        }

        val statusText = TextView(context).apply {
            text = if (isTerminal) {
                " • ${trace.currentState.name}: $actionDesc"
            } else {
                " Step ${trace.steps.size}/$maxSteps • $actionDesc"
            }
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 12f
            setPadding(dp(8), 0, dp(8), 0)
            maxLines = 1
        }
        topRow.addView(
            statusText,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        if (!isTerminal) {
            val stopBtn = Button(context).apply {
                text = "STOP"
                textSize = 11f
                setTextColor(Color.WHITE)
                setPadding(dp(10), dp(2), dp(10), dp(2))
                minHeight = dp(36)
                minimumHeight = dp(36)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#DC2626"))
                    cornerRadius = dp(8).toFloat()
                }
                setOnClickListener { traceBus.stop() }
            }
            topRow.addView(stopBtn)
        }
        root.addView(topRow)

        // Expanded confirmation controls when paused at AWAITING_CONFIRMATION
        if (trace.currentState == AgentStepState.AWAITING_CONFIRMATION) {
            val pendingLabel = lastStep?.action?.let { ActionPromptBuilder.formatActionShort(it) }
                ?: "Confirm irreversible action"
            val promptView = TextView(context).apply {
                text = "Confirm: $pendingLabel"
                setTextColor(Color.parseColor("#FDE047"))
                textSize = 12f
                setPadding(0, dp(8), 0, dp(6))
            }
            root.addView(promptView)

            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val approveBtn = Button(context).apply {
                text = "Approve"
                textSize = 12f
                setTextColor(Color.parseColor("#0F172A"))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#22C55E"))
                    cornerRadius = dp(8).toFloat()
                }
                setOnClickListener { traceBus.approvePendingStep() }
            }
            val rejectBtn = Button(context).apply {
                text = "Reject"
                textSize = 12f
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#475569"))
                    cornerRadius = dp(8).toFloat()
                }
                setOnClickListener { traceBus.rejectPendingStep() }
            }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
            val lpEnd = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            btnRow.addView(approveBtn, lp)
            btnRow.addView(rejectBtn, lpEnd)
            root.addView(btnRow)
        }

        if (isTerminal) {
            dismissJob = scope?.launch {
                delay(TERMINAL_DISPLAY_MS)
                detachOverlay()
            }
        }
    }

    private fun ensureOverlayAttached(): LinearLayout? {
        overlayView?.let { return it }
        val wm = windowManager ?: return null
        val dp = { v: Int ->
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                v.toFloat(),
                context.resources.displayMetrics
            ).toInt()
        }
        val container = LinearLayout(context).apply {
            tag = OVERLAY_VIEW_TAG
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F172A"))
                setStroke(dp(1), Color.parseColor("#475569"))
                cornerRadius = dp(16).toFloat()
            }
            elevation = dp(8).toFloat()
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(48)
        }
        return try {
            wm.addView(container, params)
            overlayView = container
            container
        } catch (_: Exception) {
            null
        }
    }

    private fun detachOverlay() {
        val view = overlayView ?: return
        overlayView = null
        try {
            windowManager?.removeViewImmediate(view)
        } catch (_: Exception) {
            // Ignore if window is already detached
        }
    }

    private fun shortRamBadge(tier: RamCapabilityTier): String = when (tier) {
        RamCapabilityTier.TIER_4GB_LITE -> "4GB"
        RamCapabilityTier.TIER_6GB_MODEST -> "6GB"
        RamCapabilityTier.TIER_8GB_EXPANDED -> "8GB"
        RamCapabilityTier.TIER_12GB_PLUS_SUPER -> "12GB+"
    }

    companion object {
        const val OVERLAY_VIEW_TAG = "agentdesk_action_overlay_pill"
        private const val TERMINAL_DISPLAY_MS = 2_500L
        private val TERMINAL_STATES = setOf(
            AgentStepState.COMPLETED,
            AgentStepState.FAILED,
            AgentStepState.STOPPED
        )
    }
}
