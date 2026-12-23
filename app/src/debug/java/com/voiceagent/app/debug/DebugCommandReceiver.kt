package com.voiceagent.app.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.voiceagent.app.accessibility.AgentAccessibilityService
import com.voiceagent.app.agent.AgentEngine
import com.voiceagent.app.voice.VoiceForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Debug-only ADB test harness:
 *   adb shell am broadcast -a com.voiceagent.DEBUG -n com.voiceagent.app/.debug.DebugCommandReceiver \
 *     --es op <start_voice|stop_voice|cmd|voice_sim|pause|resume|dump_tree|test_screenshot|status> [--es text "..."]
 */
class DebugCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val op = intent.getStringExtra("op") ?: return
        val text = intent.getStringExtra("text").orEmpty()
        AgentEngine.log("🧪 [DEBUG] op=$op text=$text")

        when (op) {
            "start_voice" -> VoiceForegroundService.start(context)
            "stop_voice" -> VoiceForegroundService.stop(context)
            "cmd" -> AgentEngine.submitCommand(context, text, fromVoice = false)
            "voice_sim" -> {
                // Simulate exact VoiceForegroundService speech routing (tests pause/exec lock!)
                val st = AgentEngine.state.value
                val clean = text.trim()
                val stopWords = setOf("停", "停止", "暂停", "取消", "休眠", "stop")
                val resumeWords = setOf("开始", "继续", "恢复", "唤醒", "start", "resume")
                when {
                    st.isPaused -> {
                        if (clean in resumeWords) AgentEngine.resumeListening("DEBUG语音恢复")
                        else AgentEngine.log("⏸ [DEBUG] 已暂停休眠，忽略语音: $clean")
                    }
                    st.isExecuting -> {
                        if (clean in stopWords) AgentEngine.stopAll("DEBUG语音喊停", enterPaused = true)
                        else AgentEngine.log("🔇 [DEBUG] 任务执行中，已忽略语音: $clean")
                    }
                    clean in stopWords -> AgentEngine.stopAll("DEBUG语音暂停", enterPaused = true)
                    else -> AgentEngine.submitCommand(context, clean, fromVoice = true)
                }
            }
            "pause" -> AgentEngine.stopAll("DEBUG暂停", enterPaused = true)
            "resume" -> AgentEngine.resumeListening("DEBUG恢复")
            "status" -> {
                val st = AgentEngine.state.value
                val a11y = AgentAccessibilityService.instance != null
                AgentEngine.log(
                    "📊 [STATUS] a11y=$a11y voiceSvc=${st.isVoiceServiceRunning} " +
                        "listening=${st.isListening} paused=${st.isPaused} executing=${st.isExecuting} " +
                        "mic=${"%.2f".format(st.micLevel)} status=\"${st.statusText}\""
                )
            }
            "dump_tree" -> {
                val svc = AgentAccessibilityService.instance
                if (svc == null) {
                    AgentEngine.log("🧪 [DUMP_TREE] 无障碍未连接")
                } else {
                    val t0 = System.currentTimeMillis()
                    val snap = svc.captureScreenSnapshot()
                    val dt = System.currentTimeMillis() - t0
                    AgentEngine.log(
                        "🧪 [DUMP_TREE] pkg=${snap.packageName} count=${snap.elements.size} (${dt}ms)\n" +
                            snap.summaryText.take(1500)
                    )
                }
            }
            "test_screenshot" -> {
                val svc = AgentAccessibilityService.instance
                if (svc == null) {
                    AgentEngine.log("🧪 [SHOT] 无障碍未连接")
                } else {
                    CoroutineScope(Dispatchers.Default).launch {
                        val t0 = System.currentTimeMillis()
                        val snap = svc.captureScreenSnapshot()
                        val b64 = svc.captureAnnotatedScreenshotBase64(snap)
                        val dt = System.currentTimeMillis() - t0
                        AgentEngine.log(
                            "🧪 [SHOT] ok=${b64 != null} kb=${(b64?.length ?: 0) / 1024} (${dt}ms)"
                        )
                    }
                }
            }
        }
    }
}
