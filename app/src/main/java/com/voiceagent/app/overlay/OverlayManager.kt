package com.voiceagent.app.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.voiceagent.app.agent.AgentEngine
import com.voiceagent.app.agent.AgentUiState
import kotlin.math.abs

class OverlayManager(private val context: Context) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var rootView: LinearLayout? = null
    private var statusView: TextView? = null
    private var stopButton: Button? = null
    private var approvalRow: LinearLayout? = null
    private var approvalText: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    fun show() {
        if (rootView != null) return
        if (!Settings.canDrawOverlays(context)) return

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6141A24"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#4D7CC4FF"))
            }
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val status = TextView(context).apply {
            text = "🎤 语音助手待命"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxWidth = dp(180)
            maxLines = 2
        }

        val stopBtn = Button(context).apply {
            text = "停止"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(10), dp(2), dp(10), dp(2))
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#D9383A"))
                cornerRadius = dp(12).toFloat()
            }
            visibility = View.GONE
            setOnClickListener {
                AgentEngine.stopAll("悬浮窗急停")
            }
        }

        val stopLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8) }

        topRow.addView(status)
        topRow.addView(stopBtn, stopLp)
        container.addView(topRow)

        val approveContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(6), 0, 0)
        }

        val approveMsg = TextView(context).apply {
            setTextColor(Color.parseColor("#FFD166"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxWidth = dp(220)
        }

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }

        val allowBtn = Button(context).apply {
            text = "允许"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2A9D8F"))
                cornerRadius = dp(10).toFloat()
            }
            setOnClickListener { AgentEngine.resolveApproval(true) }
        }

        val denyBtn = Button(context).apply {
            text = "取消"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#6C757D"))
                cornerRadius = dp(10).toFloat()
            }
            setOnClickListener { AgentEngine.resolveApproval(false) }
        }

        btnRow.addView(allowBtn)
        btnRow.addView(
            denyBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        )

        approveContainer.addView(approveMsg)
        approveContainer.addView(btnRow)
        container.addView(approveContainer)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(120)
        }

        attachDragBehavior(container, params)

        windowManager.addView(container, params)
        rootView = container
        statusView = status
        stopButton = stopBtn
        approvalRow = approveContainer
        approvalText = approveMsg
        layoutParams = params
    }

    fun update(state: AgentUiState) {
        val status = statusView ?: return
        val prefix = when {
            state.isExecuting -> "⚡ "
            state.isPaused -> "⏸ "
            state.isListening -> "🎤 "
            else -> "● "
        }
        status.text = prefix + state.statusText
        stopButton?.apply {
            when {
                state.isExecuting -> {
                    text = "停止"
                    visibility = View.VISIBLE
                    setOnClickListener { AgentEngine.stopAll("悬浮窗急停", enterPaused = true) }
                }
                state.isPaused -> {
                    text = "继续"
                    visibility = View.VISIBLE
                    setOnClickListener { AgentEngine.resumeListening("点击悬浮窗恢复") }
                }
                else -> {
                    visibility = View.GONE
                }
            }
        }

        val pending = state.pendingApproval
        if (pending != null) {
            approvalText?.text = pending.description
            approvalRow?.visibility = View.VISIBLE
        } else {
            approvalRow?.visibility = View.GONE
        }
    }

    fun hide() {
        val view = rootView ?: return
        try {
            windowManager.removeView(view)
        } catch (_: Throwable) {
        }
        rootView = null
        statusView = null
        stopButton = null
        approvalRow = null
        approvalText = null
        layoutParams = null
    }

    private fun attachDragBehavior(view: View, params: WindowManager.LayoutParams) {
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var dragged = false

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 6 || abs(dy) > 6) dragged = true
                    params.x = initialX + dx
                    params.y = initialY + dy
                    try {
                        windowManager.updateViewLayout(view, params)
                    } catch (_: Throwable) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged && AgentEngine.state.value.isExecuting) {
                        AgentEngine.stopAll("点击悬浮球急停")
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
}
