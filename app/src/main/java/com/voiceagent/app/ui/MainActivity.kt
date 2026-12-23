package com.voiceagent.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.voiceagent.app.accessibility.AgentAccessibilityService
import com.voiceagent.app.agent.AgentEngine
import com.voiceagent.app.config.AgentConfig
import com.voiceagent.app.voice.VoiceForegroundService

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AgentHomeScreen()
                }
            }
        }
    }
}

@Composable
private fun AgentHomeScreen() {
    val context = LocalContext.current
    val agentState by AgentEngine.state.collectAsState()
    val a11yConnected by AgentAccessibilityService.connected.collectAsState()

    var settings by remember { mutableStateOf(AgentConfig.load(context)) }
    var quickCommand by remember { mutableStateOf("") }
    var refreshTick by remember { mutableStateOf(0) }

    val micGranted = remember(refreshTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }
    val overlayGranted = remember(refreshTick) { Settings.canDrawOverlays(context) }
    val batteryIgnored = remember(refreshTick) { isIgnoringBatteryOptimizations(context) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshTick++
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "DroidSky 手机语音控屏助手",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold
        )

        // Status & primary control card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("当前状态: ${agentState.statusText}", fontWeight = FontWeight.Medium)
                if (agentState.isVoiceServiceRunning) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("麦克风音量", fontSize = 12.sp, color = Color.Gray)
                        LinearProgressIndicator(
                            progress = { agentState.micLevel },
                            modifier = Modifier.weight(1f).height(6.dp)
                        )
                    }
                }
                if (agentState.lastHeard.isNotEmpty()) {
                    Text("最近指令: ${agentState.lastHeard}", fontSize = 13.sp, color = Color.Gray)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (agentState.isVoiceServiceRunning) {
                                VoiceForegroundService.stop(context)
                            } else {
                                if (!micGranted) {
                                    val perms = buildList {
                                        add(Manifest.permission.RECORD_AUDIO)
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                            add(Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                    }.toTypedArray()
                                    permissionLauncher.launch(perms)
                                } else {
                                    VoiceForegroundService.start(context)
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (agentState.isVoiceServiceRunning) "停止后台语音" else "启动后台语音")
                    }

                    if (agentState.isExecuting) {
                        Button(
                            onClick = { AgentEngine.stopAll("主页急停") },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD9383A))
                        ) {
                            Text("急停")
                        }
                    }
                }
            }
        }

        // Quick text command test box
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("快捷文字测试（同样支持语音）", fontWeight = FontWeight.SemiBold)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = quickCommand,
                        onValueChange = { quickCommand = it },
                        placeholder = { Text("例如：打开淘宝搜粉色拍立得") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            if (quickCommand.isNotBlank()) {
                                AgentEngine.submitCommand(context, quickCommand)
                                quickCommand = ""
                            }
                        }
                    ) {
                        Text("执行")
                    }
                }
            }
        }

        // Permissions checklist (OriginOS friendly)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("权限检查（iQOO / OriginOS）", fontWeight = FontWeight.SemiBold)
                    OutlinedButton(onClick = { refreshTick++ }) { Text("刷新") }
                }
                PermissionRow(
                    title = "1. 麦克风权限",
                    granted = micGranted,
                    onGrant = {
                        val perms = buildList {
                            add(Manifest.permission.RECORD_AUDIO)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                add(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }.toTypedArray()
                        permissionLauncher.launch(perms)
                    }
                )
                PermissionRow(
                    title = "2. 无障碍服务（核心控屏）",
                    granted = a11yConnected,
                    onGrant = {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                )
                PermissionRow(
                    title = "3. 悬浮窗（状态球与急停）",
                    granted = overlayGranted,
                    onGrant = {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    }
                )
                PermissionRow(
                    title = "4. 后台高耗电/电池白名单",
                    granted = batteryIgnored,
                    onGrant = {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    }
                )
                Text(
                    text = "提示：OriginOS 若提示「受限设置」无法开启无障碍，请先进入本应用的「应用信息 → 右上角更多 → 允许受限设置」。",
                    fontSize = 12.sp,
                    color = Color.Gray
                )
            }
        }

        // DeepSeek API settings
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("模型与视觉识图配置（OpenAI 兼容）", fontWeight = FontWeight.SemiBold)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            settings = settings.copy(
                                baseUrl = "https://api.deepseek.com",
                                model = "deepseek-chat",
                                attachScreenshot = false
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("DeepSeek文本", fontSize = 11.sp) }

                    OutlinedButton(
                        onClick = {
                            settings = settings.copy(
                                baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
                                model = "qwen-vl-max",
                                attachScreenshot = true
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("通义VL识图", fontSize = 11.sp) }

                    OutlinedButton(
                        onClick = {
                            settings = settings.copy(
                                baseUrl = "https://openrouter.ai/api/v1",
                                model = "google/gemini-2.5-flash",
                                attachScreenshot = true
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Gemini识图", fontSize = 11.sp) }
                }

                OutlinedTextField(
                    value = settings.apiKey,
                    onValueChange = { settings = settings.copy(apiKey = it) },
                    label = { Text("API Key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = settings.baseUrl,
                    onValueChange = { settings = settings.copy(baseUrl = it) },
                    label = { Text("Base URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = settings.model,
                    onValueChange = { settings = settings.copy(model = it) },
                    label = { Text("Model（如 deepseek-chat / deepseek-flash）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = settings.wakeWord,
                    onValueChange = { settings = settings.copy(wakeWord = it) },
                    label = { Text("唤醒词（留空 = 直接说指令无需唤醒词）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("语境纠错与指令修复（减少听错）", fontSize = 13.sp)
                    Switch(
                        checked = settings.contextRepairEnabled,
                        onCheckedChange = { settings = settings.copy(contextRepairEnabled = it) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("全自动执行下单/发消息（不二次弹窗）", fontSize = 13.sp)
                    Switch(
                        checked = settings.autoExecuteSensitive,
                        onCheckedChange = { settings = settings.copy(autoExecuteSensitive = it) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("视觉识图（截图画红框编号，不支持时自动降级）", fontSize = 13.sp)
                    Switch(
                        checked = settings.attachScreenshot,
                        onCheckedChange = { settings = settings.copy(attachScreenshot = it) }
                    )
                }

                Button(
                    onClick = {
                        AgentConfig.save(context, settings)
                        AgentEngine.log("💾 配置已保存 (model=${settings.model})")
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("保存配置")
                }
            }
        }

        // Execution log viewer
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("运行日志", fontWeight = FontWeight.SemiBold)
                HorizontalDivider()
                Spacer(modifier = Modifier.height(4.dp))
                if (agentState.logs.isEmpty()) {
                    Text("暂无日志", fontSize = 12.sp, color = Color.Gray)
                } else {
                    agentState.logs.takeLast(20).forEach { line ->
                        Text(line, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(title: String, granted: Boolean, onGrant: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = if (granted) "✅ $title" else "❌ $title",
            fontSize = 13.sp
        )
        if (!granted) {
            OutlinedButton(onClick = onGrant) { Text("去开启") }
        }
    }
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}
