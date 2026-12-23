package com.voiceagent.app.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.voiceagent.app.agent.AgentEngine
import com.voiceagent.app.config.AgentConfig
import com.voiceagent.app.overlay.OverlayManager
import com.voiceagent.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class VoiceForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "voice_agent_channel"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_STOP_SERVICE = "com.voiceagent.app.ACTION_STOP_SERVICE"
        private const val SAMPLE_RATE = 16000
        private const val VAD_WINDOW_SIZE = 512 // 32ms at 16kHz (required by Silero VAD)

        fun start(context: Context) {
            val intent = Intent(context, VoiceForegroundService::class.java)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, VoiceForegroundService::class.java))
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var overlayManager: OverlayManager? = null
    private var audioJob: Job? = null

    @Volatile
    private var active = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        overlayManager = OverlayManager(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SERVICE) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification("SenseVoice 高精度离线语音运行中")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (!active) {
            active = true
            AgentEngine.setVoiceServiceRunning(true)
            overlayManager?.show()
            observeAgentState()
            startSenseVoiceLoop()
        }

        return START_STICKY
    }

    private fun observeAgentState() {
        serviceScope.launch {
            AgentEngine.state.collect { st ->
                overlayManager?.update(st)
            }
        }
    }

    private fun startSenseVoiceLoop() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            AgentEngine.log("⚠️ 缺少麦克风权限，无法启动语音识别")
            AgentEngine.setListening(false, "缺少麦克风权限")
            return
        }

        audioJob?.cancel()
        audioJob = serviceScope.launch(Dispatchers.IO) {
            AgentEngine.setListening(false, "加载 SenseVoice 模型...")
            AgentEngine.log("⏳ 正在加载 Silero VAD + SenseVoice 高精度中文模型...")

            val loadedVad = try {
                createVad()
            } catch (t: Throwable) {
                AgentEngine.log("❌ Silero VAD 加载失败: ${t.message}")
                AgentEngine.setListening(false, "VAD 加载失败")
                return@launch
            }

            val loadedRec = try {
                createSenseVoiceRecognizer()
            } catch (t: Throwable) {
                loadedVad.release()
                AgentEngine.log("❌ SenseVoice 模型加载失败: ${t.message}")
                AgentEngine.setListening(false, "语音模型加载失败")
                return@launch
            }
            AgentEngine.log("✅ SenseVoice 高精度离线语音已就绪")

            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufferSize = maxOf(minBuf * 2, SAMPLE_RATE)

            val recorderPair = createAudioRecord(bufferSize)
            if (recorderPair == null) {
                AgentEngine.log("❌ 麦克风初始化失败（可能被其他应用占用）")
                AgentEngine.setListening(false, "麦克风初始化失败")
                return@launch
            }
            val (recorder, sourceName) = recorderPair
            AgentEngine.log("🎙️ 麦克风已打开 (源=$sourceName)")

            val shortBuf = ShortArray(VAD_WINDOW_SIZE)
            val floatBuf = FloatArray(VAD_WINDOW_SIZE)
            var chunkCount = 0
            var maxPeakWindow = 0
            var wasSpeaking = false

            try {
                recorder.startRecording()
                if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    AgentEngine.log("❌ 麦克风未能进入录音状态 (state=${recorder.recordingState})")
                    AgentEngine.setListening(false, "录音启动失败")
                    return@launch
                }
                AgentEngine.setListening(true, "SenseVoice 聆听中...")

                while (isActive && active) {
                    val read = recorder.read(shortBuf, 0, shortBuf.size)
                    if (read <= 0) {
                        delay(30)
                        continue
                    }

                    var peak = 0
                    for (i in 0 until read) {
                        val s = shortBuf[i].toInt()
                        val absVal = if (s < 0) -s else s
                        if (absVal > peak) peak = absVal
                        floatBuf[i] = s / 32768.0f
                    }
                    if (peak > maxPeakWindow) maxPeakWindow = peak
                    chunkCount++

                    if (chunkCount % 6 == 0) { // ~192ms UI refresh
                        AgentEngine.setMicLevel((peak / 8000f).coerceIn(0f, 1f))
                    }
                    if (chunkCount == 60) { // ~2 seconds diagnostic
                        if (maxPeakWindow == 0) {
                            AgentEngine.log("⚠️ 麦克风前2秒采集全为0（请检查系统麦克风隐私开关）")
                        } else {
                            AgentEngine.log("📶 麦克风信号正常 (峰值=$maxPeakWindow)")
                        }
                    }

                    val samples = if (read == floatBuf.size) floatBuf else floatBuf.copyOf(read)
                    loadedVad.acceptWaveform(samples)

                    val speakingNow = loadedVad.isSpeechDetected()
                    val stNow = AgentEngine.state.value
                    if (speakingNow && !wasSpeaking && !stNow.isExecuting && !stNow.isPaused) {
                        AgentEngine.setListening(true, "正在收音...")
                    }
                    wasSpeaking = speakingNow

                    while (!loadedVad.empty()) {
                        val segment = loadedVad.front()
                        loadedVad.pop()

                        val segSamples = segment.samples
                        // Skip ultra-short clicks/pops (< 0.25s)
                        if (segSamples.size < SAMPLE_RATE / 4) continue

                        val curState = AgentEngine.state.value
                        val executing = curState.isExecuting
                        val paused = curState.isPaused
                        // While executing or paused, only decode short utterances (<= 2.5s)
                        // to catch "停/停止" or "开始/继续"; skip long background chatter!
                        if ((executing || paused) && segSamples.size > (SAMPLE_RATE * 2.5f).toInt()) {
                            continue
                        }

                        if (!executing && !paused) {
                            AgentEngine.setListening(true, "识别语音中...")
                        }

                        val text = decodeWithSenseVoice(loadedRec, segSamples)
                        if (text.isNotEmpty()) {
                            handleRecognizedSpeech(text, executing, paused)
                        } else if (!AgentEngine.state.value.isExecuting && !AgentEngine.state.value.isPaused) {
                            AgentEngine.setListening(true, "SenseVoice 聆听中...")
                        }
                    }
                }
            } catch (t: Throwable) {
                if (active) {
                    AgentEngine.log("⚠️ 语音监听异常: ${t.message}")
                    AgentEngine.setListening(false, "语音异常")
                }
            } finally {
                try {
                    recorder.stop()
                } catch (_: Throwable) {
                }
                try {
                    recorder.release()
                } catch (_: Throwable) {
                }
                try {
                    loadedVad.release()
                } catch (_: Throwable) {
                }
                try {
                    loadedRec.release()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun decodeWithSenseVoice(rec: OfflineRecognizer, samples: FloatArray): String {
        val stream = rec.createStream()
        return try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            rec.decode(stream)
            rec.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    private fun handleRecognizedSpeech(spoken: String, wasExecuting: Boolean, wasPaused: Boolean) {
        val clean = spoken.trim().trimEnd('。', '！', '？', '.', '!', '?', '，', ',')
        if (clean.isEmpty()) return

        // 1. Paused / Standby lock: ignore EVERYTHING until the user says "开始" or "继续"!
        if (wasPaused || AgentEngine.state.value.isPaused) {
            if (isResumeWord(clean)) {
                AgentEngine.resumeListening("语音恢复 ($clean)")
            } else {
                AgentEngine.log("⏸ 已暂停休眠，忽略语音: $clean")
            }
            return
        }

        // 2. Execution-time lock: ONLY stop words can interrupt (and enter paused standby)!
        if (wasExecuting || AgentEngine.state.value.isExecuting) {
            if (isInterruptWord(clean)) {
                AgentEngine.stopAll("语音喊停 ($clean)", enterPaused = true)
            } else {
                AgentEngine.log("🔇 任务执行中，已忽略语音: $clean")
            }
            return
        }

        // 3. Idle listening: saying "停止/暂停" also puts the assistant into paused standby.
        if (isInterruptWord(clean)) {
            AgentEngine.stopAll("语音暂停 ($clean)", enterPaused = true)
            return
        }

        val settings = AgentConfig.load(this)
        val wakeWord = settings.wakeWord.trim()
        val commandText = if (wakeWord.isNotEmpty()) {
            val idx = clean.indexOf(wakeWord, ignoreCase = true)
            if (idx < 0) {
                AgentEngine.setListening(true, "SenseVoice 聆听中...")
                return
            }
            clean.substring(idx + wakeWord.length).trim(' ', '，', ',', '。', '：', ':')
        } else {
            clean
        }

        if (commandText.isNotEmpty()) {
            AgentEngine.submitCommand(this, commandText, fromVoice = true)
        } else {
            AgentEngine.setListening(true, "SenseVoice 聆听中...")
        }
    }

    private fun isInterruptWord(text: String): Boolean {
        val c = text.trim().lowercase()
        return c == "停" || c == "停止" || c == "暂停" || c == "取消" || c == "停一下" ||
            c == "别动" || c == "不要动" || c == "停下来" || c == "休眠" || c == "stop" || c == "cancel"
    }

    private fun isResumeWord(text: String): Boolean {
        val c = text.trim().lowercase()
        return c == "开始" || c == "继续" || c == "恢复" || c == "唤醒" ||
            c == "开始监听" || c == "继续监听" || c == "start" || c == "resume"
    }

    private fun createVad(): Vad {
        val config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = "silero_vad.onnx",
                threshold = 0.58f,
                minSilenceDuration = 1.5f,
                minSpeechDuration = 0.30f,
                windowSize = VAD_WINDOW_SIZE,
                maxSpeechDuration = 18.0f
            ),
            sampleRate = SAMPLE_RATE,
            numThreads = 1,
            provider = "cpu",
            debug = false
        )
        return Vad(assetManager = assets, config = config)
    }

    private fun createSenseVoiceRecognizer(): OfflineRecognizer {
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(
                    model = "sherpa-sensevoice/model.int8.onnx",
                    language = "zh",
                    useInverseTextNormalization = true
                ),
                tokens = "sherpa-sensevoice/tokens.txt",
                numThreads = 2,
                debug = false,
                provider = "cpu"
            ),
            decodingMethod = "greedy_search"
        )
        return OfflineRecognizer(assetManager = assets, config = config)
    }

    private fun createAudioRecord(bufferSize: Int): Pair<AudioRecord, String>? {
        val sources = listOf(
            MediaRecorder.AudioSource.MIC to "MIC",
            MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION",
            MediaRecorder.AudioSource.DEFAULT to "DEFAULT"
        )
        for ((src, name) in sources) {
            try {
                val rec = AudioRecord(
                    src,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    return rec to name
                }
                rec.release()
            } catch (_: Throwable) {
            }
        }
        return null
    }

    override fun onDestroy() {
        active = false
        audioJob?.cancel()
        audioJob = null
        overlayManager?.hide()
        overlayManager = null
        AgentEngine.setVoiceServiceRunning(false)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "后台语音指令服务",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "保持后台高精度离线语音监听与悬浮状态指示"
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(content: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, VoiceForegroundService::class.java).setAction(ACTION_STOP_SERVICE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("VoiceAgent 离线语音运行中")
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "停止服务", stopIntent)
            .build()
    }
}
