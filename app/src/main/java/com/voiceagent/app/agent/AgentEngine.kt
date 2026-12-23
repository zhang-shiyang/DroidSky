package com.voiceagent.app.agent

import android.content.Context
import android.util.Log
import com.voiceagent.app.accessibility.AgentAccessibilityService
import com.voiceagent.app.config.AgentConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class PendingApproval(
    val description: String,
    val deferred: CompletableDeferred<Boolean>
)

data class AgentUiState(
    val isVoiceServiceRunning: Boolean = false,
    val isListening: Boolean = false,
    val isPaused: Boolean = false,
    val isExecuting: Boolean = false,
    val statusText: String = "待命",
    val lastHeard: String = "",
    val micLevel: Float = 0f,
    val pendingApproval: PendingApproval? = null,
    val logs: List<String> = emptyList()
)

object AgentEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val client = DeepSeekClient()
    private val sessionCounter = AtomicLong(0)
    private var activeJob: Job? = null

    private val _state = MutableStateFlow(AgentUiState())
    val state: StateFlow<AgentUiState> = _state

    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    fun setVoiceServiceRunning(running: Boolean) {
        _state.update {
            it.copy(
                isVoiceServiceRunning = running,
                isListening = if (!running) false else it.isListening,
                isPaused = false,
                micLevel = if (!running) 0f else it.micLevel,
                statusText = if (running) "后台语音待命中" else "服务已停止"
            )
        }
    }

    fun setMicLevel(level: Float) {
        _state.update { it.copy(micLevel = level.coerceIn(0f, 1f)) }
    }

    fun setListening(listening: Boolean, note: String? = null) {
        _state.update { current ->
            current.copy(
                isListening = listening,
                statusText = when {
                    current.isExecuting -> current.statusText
                    current.isPaused -> "已暂停（说\"开始\"或\"继续\"恢复）"
                    note != null -> note
                    listening -> "SenseVoice 聆听中..."
                    current.isVoiceServiceRunning -> "后台语音待命中"
                    else -> "待命"
                }
            )
        }
    }

    fun resumeListening(reason: String = "已恢复聆听") {
        if (!_state.value.isPaused) return
        log("▶️ $reason")
        _state.update {
            it.copy(
                isPaused = false,
                statusText = if (it.isVoiceServiceRunning) "SenseVoice 聆听中..." else "待命"
            )
        }
    }

    fun resolveApproval(approved: Boolean) {
        val pending = _state.value.pendingApproval ?: return
        _state.update { it.copy(pendingApproval = null) }
        pending.deferred.complete(approved)
    }

    fun stopAll(reason: String = "已手动停止", enterPaused: Boolean = true) {
        sessionCounter.incrementAndGet()
        resolveApproval(false)
        activeJob?.cancel()
        activeJob = null
        val pauseNow = enterPaused && _state.value.isVoiceServiceRunning
        log(if (pauseNow) "⏸ $reason（已暂停，说\"开始\"或\"继续\"恢复）" else "⏹ $reason")
        _state.update {
            it.copy(
                isExecuting = false,
                isPaused = pauseNow,
                pendingApproval = null,
                statusText = when {
                    pauseNow -> "已暂停（说\"开始\"或\"继续\"恢复）"
                    it.isVoiceServiceRunning -> "已停止，继续待命"
                    else -> "已停止"
                }
            )
        }
    }

    /**
     * @param fromVoice true when triggered by microphone ASR; false when typed manually.
     * During execution, voice input is strictly locked: ONLY explicit stop commands can interrupt.
     */
    fun submitCommand(context: Context, rawText: String, fromVoice: Boolean = false) {
        val text = rawText.trim()
        if (text.isEmpty()) return

        val immediateLocal = LocalCommandRouter.parse(text)
        if (immediateLocal is LocalCommand.Stop) {
            stopAll(if (fromVoice) "语音喊停" else "手动停止")
            return
        }

        // Execution-time voice lock: ignore all non-stop speech while a task is running!
        if (fromVoice && _state.value.isExecuting) {
            log("🔇 任务执行中，已忽略语音: $text")
            return
        }

        _state.update { it.copy(lastHeard = text) }
        log(if (fromVoice) "🎤 收到语音: $text" else "⌨️ 收到文字: $text")

        val token = sessionCounter.incrementAndGet()
        activeJob?.cancel()
        activeJob = scope.launch {
            processCommand(context.applicationContext, token, text, fromVoice)
        }
    }

    private suspend fun processCommand(
        context: Context,
        token: Long,
        rawText: String,
        fromVoice: Boolean
    ) {
        val svc = AgentAccessibilityService.instance
        if (svc == null) {
            updateStatus("请先开启无障碍服务")
            log("⚠️ 无障碍服务未开启，无法执行指令")
            return
        }

        val settings = AgentConfig.load(context)

        // Instant zero-API local shortcut for unambiguous commands (scroll/back/home/exact openApp).
        val local = LocalCommandRouter.parse(rawText)
        if (local != null) {
            if (local is LocalCommand.Stop) {
                stopAll("指令停止", enterPaused = true)
                return
            }
            if (local is LocalCommand.OpenApp) {
                // Only shortcut locally if the app name actually matches an installed app;
                // otherwise fall through to single-call LLM repair (e.g. "打开桃宝" -> "打开淘宝").
                val opened = svc.openApp(local.appName)
                if (opened != null) {
                    log("⚡ 本地秒开: $opened")
                    _state.update {
                        it.copy(
                            isExecuting = false,
                            statusText = if (it.isVoiceServiceRunning) "SenseVoice 聆听中..." else "待命"
                        )
                    }
                    return
                }
            } else {
                runLocalCommand(token, svc, local)
                return
            }
        }

        // Single-call fast pipeline: Step 1 merges ASR context repair + first action!
        runLlmLoop(
            settings = settings,
            svc = svc,
            token = token,
            initialGoal = rawText,
            needContextRepair = fromVoice && settings.contextRepairEnabled
        )
    }

    private suspend fun runLocalCommand(
        token: Long,
        svc: AgentAccessibilityService,
        cmd: LocalCommand
    ) {
        _state.update { it.copy(isExecuting = true, statusText = "执行快捷指令...") }
        try {
            val ok = when (cmd) {
                is LocalCommand.Scroll -> svc.scroll(cmd.direction)
                is LocalCommand.Back -> svc.pressBack()
                is LocalCommand.Home -> svc.pressHome()
                is LocalCommand.Recents -> svc.pressRecents()
                is LocalCommand.ClickIndex -> svc.clickElement(cmd.index)
                is LocalCommand.OpenApp -> {
                    val opened = svc.openApp(cmd.appName)
                    if (opened != null) {
                        log("⚡ 本地快捷打开: $opened")
                        true
                    } else {
                        log("⚠️ 未找到应用: ${cmd.appName}")
                        false
                    }
                }
                is LocalCommand.Stop -> true
            }
            if (sessionCounter.get() == token) {
                log(if (ok) "⚡ 快捷指令完成" else "⚠️ 快捷指令执行失败")
            }
        } finally {
            if (sessionCounter.get() == token) {
                _state.update {
                    it.copy(
                        isExecuting = false,
                        statusText = if (it.isVoiceServiceRunning) "SenseVoice 聆听中..." else "待命"
                    )
                }
            }
        }
    }

    private suspend fun runLlmLoop(
        settings: com.voiceagent.app.config.AgentSettings,
        svc: AgentAccessibilityService,
        token: Long,
        initialGoal: String,
        needContextRepair: Boolean
    ) {
        if (settings.apiKey.isBlank()) {
            updateStatus("请先配置 API Key")
            log("⚠️ 未填写 API Key，请在主页配置后重试")
            _state.update { it.copy(isExecuting = false) }
            return
        }

        _state.update { it.copy(isExecuting = true, statusText = "分析屏幕中...") }
        val history = mutableListOf<String>()
        var currentGoal = initialGoal
        var useVisionThisRun = settings.attachScreenshot
        var lastActionSignature = ""
        var sameActionStreak = 0
        var lastScreenHash = 0

        try {
            val installedApps = if (needContextRepair) svc.listInstalledAppNames() else emptyList()

            for (step in 1..settings.maxSteps) {
                if (sessionCounter.get() != token) return

                updateStatus("第 $step 步: 读取屏幕...")
                val snapshot = svc.captureScreenSnapshot()
                val genBeforeThink = svc.windowGeneration()
                val screenHash = snapshot.summaryText.hashCode()
                val screenshot = if (useVisionThisRun) {
                    svc.captureAnnotatedScreenshotBase64(snapshot)
                } else {
                    null
                }

                if (sessionCounter.get() != token) return
                updateStatus(
                    if (screenshot != null) "第 $step 步: 识图思考中..." else "第 $step 步: 思考中..."
                )

                val action = withContext(Dispatchers.IO) {
                    client.decideNextAction(
                        settings = settings,
                        userGoal = currentGoal,
                        stepNumber = step,
                        history = history,
                        screenSummary = snapshot.summaryText,
                        screenshotBase64 = screenshot,
                        needContextRepair = (step == 1 && needContextRepair),
                        installedApps = if (step == 1) installedApps else emptyList()
                    )
                }

                if (sessionCounter.get() != token) return

                if (action.visionFallbackUsed) {
                    useVisionThisRun = false
                    log("⚠️ 当前模型 (${settings.model}) 不支持图片，已自动降级为控件树模式；如需识图请切换多模态模型")
                }

                if (step == 1 && action.ignore) {
                    log("🧹 语境判定为无关杂音，已忽略: $initialGoal")
                    updateStatus(if (_state.value.isVoiceServiceRunning) "SenseVoice 聆听中..." else "待命")
                    return
                }

                if (step == 1 && !action.correctedGoal.isNullOrBlank() && action.correctedGoal != currentGoal) {
                    log("✨ 语境修复: \"$currentGoal\" → \"${action.correctedGoal}\"")
                    currentGoal = action.correctedGoal
                    _state.update { it.copy(lastHeard = currentGoal) }
                }

                val desc = describeAction(action)
                log("🤖 第 $step 步: $desc" + if (action.thought.isNotBlank()) " (${action.thought})" else "")

                if (action.action == "done") {
                    val reply = action.reply.ifBlank { "已完成指令" }
                    log("✅ $reply")
                    updateStatus(reply)
                    return
                }

                // Hard anti-loop guard: stop if the model repeats the exact same action on an unchanged screen.
                val sig = "${action.action}:${action.index}:${action.x}:${action.y}:${action.direction}:${action.text}"
                if (sig == lastActionSignature && screenHash == lastScreenHash) {
                    sameActionStreak++
                    if (sameActionStreak >= 2) {
                        log("🛑 检测到界面未变化且动作重复，自动结束循环")
                        updateStatus("已完成或界面未变化，已停止")
                        return
                    }
                } else {
                    sameActionStreak = 0
                    lastActionSignature = sig
                }
                lastScreenHash = screenHash

                if (action.sensitive && !settings.autoExecuteSensitive) {
                    val approved = requestUserApproval("确认执行敏感操作: $desc ?")
                    if (!approved || sessionCounter.get() != token) {
                        log("🛑 用户拒绝或超时取消: $desc")
                        updateStatus("已取消敏感操作")
                        return
                    }
                }

                // Window-change guard: if a popup/ad/page transition happened while the model was
                // thinking, skip stale clicks and re-read the fresh screen on the next step.
                if ((action.action == "click_index" || action.action == "click_point") &&
                    svc.windowGeneration() != genBeforeThink
                ) {
                    log("🛡️ 检测到弹窗或页面已切换，已拦截过期点击并重新读屏")
                    history.add("步骤$step: 页面在思考期间发生变化，已取消过期点击")
                    delay(300L)
                    continue
                }

                updateStatus("第 $step 步: $desc")
                val ok = executeAction(svc, action)
                val extraHint = if (action.action == "click_index" && action.index != null) {
                    val clickedEl = snapshot.elements.firstOrNull { it.index == action.index }
                    if (clickedEl?.editable == true) {
                        " (注意: 控件[${action.index}]已可编辑，下一步请直接用 action=input 写入文字，不要再重复点击)"
                    } else ""
                } else ""
                history.add("步骤$step: $desc -> ${if (ok) "成功" else "失败"}$extraHint")

                if (!ok) {
                    log("⚠️ 执行失败，下一轮重新读取界面调整")
                }

                val settleMs = when (action.action) {
                    "open_app" -> 1200L
                    "input" -> 750L
                    "wait" -> 1200L
                    else -> 600L
                }
                delay(settleMs)
            }

            if (sessionCounter.get() == token) {
                log("ℹ️ 已达到最大步数 (${settings.maxSteps})，自动结束")
                updateStatus("已达最大步数，待命中")
            }
        } catch (t: Throwable) {
            if (sessionCounter.get() == token) {
                val msg = t.message ?: t.javaClass.simpleName
                log("❌ 执行出错: $msg")
                updateStatus("出错: ${msg.take(30)}")
            }
        } finally {
            if (sessionCounter.get() == token) {
                _state.update {
                    it.copy(
                        isExecuting = false,
                        pendingApproval = null
                    )
                }
            }
        }
    }

    private suspend fun requestUserApproval(description: String): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        _state.update {
            it.copy(
                statusText = "等待确认...",
                pendingApproval = PendingApproval(description, deferred)
            )
        }
        val result = withTimeoutOrNull(20_000L) { deferred.await() } ?: false
        _state.update { it.copy(pendingApproval = null) }
        return result
    }

    private suspend fun executeAction(svc: AgentAccessibilityService, action: AgentAction): Boolean {
        return when (action.action) {
            "open_app" -> action.app?.let { svc.openApp(it) != null } ?: false
            "click_index" -> action.index?.let { svc.clickElement(it) } ?: false
            "click_point" -> {
                val x = action.x ?: return false
                val y = action.y ?: return false
                svc.clickPoint(x, y, normalized = true)
            }
            "input" -> {
                val text = action.text ?: return false
                svc.inputText(action.index, text, submit = action.submit)
            }
            "scroll" -> svc.scroll(action.direction ?: "down")
            "back" -> svc.pressBack()
            "home" -> svc.pressHome()
            "wait" -> true
            else -> false
        }
    }

    private fun describeAction(a: AgentAction): String = when (a.action) {
        "open_app" -> "打开应用 ${a.app.orEmpty()}"
        "click_index" -> "点击控件 [${a.index}]"
        "click_point" -> "点击坐标 (${a.x}, ${a.y})"
        "input" -> "输入 \"${a.text.orEmpty()}\"" + if (a.submit) " 并提交" else ""
        "scroll" -> "向 ${a.direction ?: "down"} 滑动"
        "back" -> "返回上一页"
        "home" -> "回到桌面"
        "wait" -> "等待页面加载"
        "done" -> a.reply.ifBlank { "完成" }
        else -> a.action
    }

    private fun updateStatus(text: String) {
        _state.update { it.copy(statusText = text) }
    }

    fun log(message: String) {
        Log.i("VoiceAgent", message)
        val ts = synchronized(timeFmt) { timeFmt.format(Date()) }
        val line = "[$ts] $message"
        _state.update { it.copy(logs = (it.logs + line).takeLast(60)) }
    }
}
