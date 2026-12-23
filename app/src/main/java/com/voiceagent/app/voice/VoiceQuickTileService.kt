package com.voiceagent.app.voice

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import com.voiceagent.app.agent.AgentEngine
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch

/**
 * Quick Settings Tile for OriginOS / Android Control Center:
 * One-tap toggle to start, resume, or stop background voice control from anywhere.
 */
class VoiceQuickTileService : TileService() {
    private val scope = MainScope()

    override fun onStartListening() {
        scope.launch {
            AgentEngine.state.collect { st ->
                val tile = qsTile ?: return@collect
                tile.state = when {
                    st.isVoiceServiceRunning && !st.isPaused -> Tile.STATE_ACTIVE
                    else -> Tile.STATE_INACTIVE
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = when {
                        !st.isVoiceServiceRunning -> "点击启动"
                        st.isPaused -> "已暂停 · 点此继续"
                        st.isExecuting -> "执行中"
                        else -> "聆听中"
                    }
                }
                tile.updateTile()
            }
        }
    }

    override fun onStopListening() {
        scope.coroutineContext.cancelChildren()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        val st = AgentEngine.state.value
        when {
            !st.isVoiceServiceRunning -> {
                val micOk = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                if (micOk) {
                    VoiceForegroundService.start(this)
                }
            }
            st.isPaused -> AgentEngine.resumeListening("快捷磁贴恢复")
            else -> VoiceForegroundService.stop(this)
        }
    }
}
