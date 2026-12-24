> [English](README.md) | **简体中文**

# DroidSky

![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Platform](https://img.shields.io/badge/Android-11%2B%20%7C%20IME%20on%2013%2B-3DDC84?style=flat-square&logo=android&logoColor=white)
![Offline ASR](https://img.shields.io/badge/Offline%20ASR-Silero%20VAD%20%2B%20SenseVoice-0EA5E9?style=flat-square)
![Vision](https://img.shields.io/badge/Vision-Set--of--Mark%20%2B%20A11y%20Tree-F59E0B?style=flat-square)
![Build](https://img.shields.io/badge/Gradle-8.7-02303A?style=flat-square&logo=gradle&logoColor=white)
![License](https://img.shields.io/badge/License-MIT-blue?style=flat-square)

**DroidSky** 是一款零电脑依赖、不绑定单一厂商的 **Android 原生后台语音控屏 Agent（Kotlin + Jetpack Compose）**，面向原生及国产 Android 手机（已在 iQOO Neo9 / OriginOS / Android 16 真机验证）。

相比依赖桌面端运行的开源方案（如 `Opensky` / `Freefall`）或强绑定高价订阅的移植客户端（如 `Joyride`），DroidSky 将 **端侧离线高精度语音引擎（`sherpa-onnx` + `Silero VAD` + 阿里 `SenseVoice-small int8`）**、**无障碍控件树与 Set-of-Mark 红框视觉标注**、**Android 13+ 原生输入法直写通道（`AccessibilityService.inputMethod`）** 以及 **OpenAI 兼容多模型决策循环（DeepSeek / 通义千问 VL / Gemini）** 完整集成进单个 Android APK，实现了“后台常驻 → 离线收音 → 首步合并语境纠错 → 跨 App 自动点击/输入/滑动/下单 → 语音锁与防误点闭环”。

> **快速入口**：[最新安装包 Release (`v0.4.1`)](https://github.com/zhang-shiyang/DroidSky/releases/latest) · [核心特性](#核心特性) · [系统架构](#系统架构) · [真机演进与问题复盘](#真机演进与关键问题复盘) · [从源码构建](#从源码构建)

---

## 核心特性

- **端侧高精度离线语音链路（完全脱离系统 `SpeechRecognizer`）**：
  - 针对国行 ROM 精简或拦截后台系统语音服务的痛点，内置 `sherpa-onnx` 原生推理库，采用 `AudioRecord (16kHz PCM)` → `Silero VAD`（`threshold=0.58`、`1.5s` 自然停顿断句、支持最长 `18s` 复合长指令）→ `SenseVoice-small (int8)` 整句离线解码，冷启动加载约 `1.9s`，无需联网即可精准识别中文指令与 App 专有名词。
  - 修复原生 C++ 推理资源跨线程释放竞态（将 `Vad.release()` / `OfflineRecognizer.release()` 严格收口至音频协程 `finally` 块），消除停止服务时的 `SIGSEGV` 风险。
- **首步合并语境纠错 + 本地毫秒级短路**：
  - `LocalCommandRouter` 对高频确定性指令（下滑/上滑/返回/回桌面/纯打开已装应用）执行**零网络本地直出**；
  - 复杂语音任务在 `DeepSeekClient.decideNextAction` 第 1 步自动注入「手机已装应用列表 + 当前屏幕控件树」，**单次 API 往返同时完成同音错字修复（如 `开桃宝搜蓝芽耳机` → `打开淘宝搜蓝牙耳机`）、背景杂音过滤与首步动作规划**，相比串行两阶段调用首步延迟直降 `1 ~ 1.5s`。
- **双轨看屏：精简无障碍树 + Set-of-Mark（红框角标）视觉识图**：
  - `UiTreeExtractor` 深度遍历前台窗口提取带编号 `[N]` 与坐标的精简控件列表，自动屏蔽 `isPassword` 密码框文本并精简无障碍事件订阅（仅监听 `typeWindowStateChanged`），避免高刷屏掉帧；
  - 开启视觉识图后，通过 Android 11+ 免弹窗 `AccessibilityService.takeScreenshot()` 截屏，并由 `Canvas` 自动为可交互控件绘制**红框与高对比度数字角标 `[1][2][3]`**，多模态模型可直接报号点击；若当前模型不支持 `image_url`（返回 400），自动捕获并无缝降级为控件树文本模式继续执行。
- **Android 13+ 三级防卡死文字输入引擎**：
  - **Priority 1（Android 13+）**：启用 `flagInputMethodEditor`，直接通过 `AccessibilityService.inputMethod.currentInputConnection` 调用 `commitText()` + `performEditorAction()`（搜索/发送/回车），不污染剪贴板，兼容淘宝/美团/WebView/自定义搜索框；
  - **Priority 2 & 3**：自动轮询等待新搜索页与键盘动画就绪，依次降级兜底 `ACTION_SET_TEXT`（带回读校验）与剪贴板 `ACTION_PASTE`。
- **任务状态机、防死循环与防误点护栏**：
  - **三态语音锁（`Listening` / `Executing` / `Paused`）**：任务执行期间屏蔽一切非急停语音，避免中途说话打断当前步骤；喊「停 / 停止 / 暂停」立即递增 `sessionCounter` 丢弃在途异步请求并进入**暂停休眠态**（忽略后续一切对话），直到明确说出「开始 / 继续 / 恢复」或点击悬浮条/下拉磁贴恢复；
  - **窗口变更防误点（`windowGeneration`）**：模型思考期间若突然弹出广告或页面跳转，自动拦截过期点击并重新读屏；
  - **硬性防死循环**：记录动作签名与屏幕摘要哈希，连续在未变化页面重复同一动作自动强制结束；
  - **便捷入口**：支持可拖动悬浮状态球（急停/恢复/敏感操作确认弹窗）与 Android 控制中心 **Quick Settings Tile（`VoiceQuickTileService`）**。

---

## 系统架构

```mermaid
flowchart LR
    MIC["AudioRecord 16kHz<br/>(ForegroundService)"] --> VAD["Silero VAD<br/>(1.5s 停顿断句)"]
    VAD --> ASR["SenseVoice-small int8<br/>(端侧离线识别)"]
    ASR --> FSM{"三态语音状态机<br/>Listening / Executing / Paused"}
    FSM -->|"停/暂停 → 休眠<br/>开始/继续 → 恢复"| CTRL["sessionCounter 急停 / 恢复"]
    FSM -->|"待命态新指令"| LOCAL{"LocalCommandRouter<br/>本地短路?"}
    LOCAL -->|"命中导航/纯打开App"| A11Y["AgentAccessibilityService"]
    LOCAL -->|"复杂多步指令"| LOOP["AgentEngine + DeepSeekClient<br/>(首步合并语境纠错 + 多步循环)"]
    A11Y -->|"UiTreeExtractor 控件树<br/>+ Set-of-Mark 红框截图"| LOOP
    LOOP -->|"JSON 动作<br/>+ windowGeneration 防误点<br/>+ 防死循环校验"| A11Y
    A11Y -->|"Android 13+ 原生 IME<br/>/ Gesture 手势 / 控件点击"| PHONE["Android 手机"]
```

---

## 核心模块目录

```text
app/src/main/java/com/voiceagent/app/
├── accessibility/
│   ├── AgentAccessibilityService.kt  # 免弹窗截屏 + Set-of-Mark 绘制 + Android 13+ 原生 IME 输入 + 手势执行
│   └── UiTreeExtractor.kt            # 精简无障碍树提取（自动屏蔽密码框）
├── agent/
│   ├── AgentEngine.kt                # 多步调度循环、三态语音锁、sessionCounter 急停、防死循环与窗口防误点
│   ├── DeepSeekClient.kt             # OpenAI 兼容客户端（首步合并语境纠错 + 识图失败自动降级）
│   └── LocalCommandRouter.kt         # 本地零延迟快捷指令路由
├── voice/
│   ├── VoiceForegroundService.kt     # 前台常驻 Silero VAD + SenseVoice 离线语音服务
│   └── VoiceQuickTileService.kt      # 系统下拉控制中心快捷磁贴
├── overlay/
│   └── OverlayManager.kt             # 可拖动悬浮状态球、急停/恢复与敏感操作确认卡
├── config/
│   └── AgentConfig.kt                # 模型预设、唤醒词、语境纠错与识图开关持久化
└── ui/
    └── MainActivity.kt               # Jetpack Compose 主界面（权限体检、模型预设、文字测试、实时音量与日志）
```

---

## 真机演进与关键问题复盘

| 版本 | 核心痛点与真机发现 | 工程解决 |
| --- | --- | --- |
| `v0.1.0 → v0.2.1` | 国行 OriginOS 限制后台第三方调用系统 `SpeechRecognizer`；`VOICE_RECOGNITION` 音频源增益极低 | 切换为原生 `AudioRecord (MIC)` + 端侧 `sherpa-onnx`；新增主页实时音量条与线程安全日志状态更新 |
| `v0.3.0 → v0.3.1` | 14M 小模型中文专有名词识别差；停止服务时主线程释放 native 指针引发 `SIGSEGV` | 升级为 `Silero VAD + SenseVoice-small (int8)`；native 指针释放统一收口到 IO 协程 `finally` 块 |
| `v0.3.2 → v0.3.4` | ADB 抓包发现模型在淘宝搜索页对 `[可输入]` 框连点 6 次浪费 15s；`0.65s` 断句过短打断长句；喊停后杂音重触发 | 禁止对 `[可输入]` 节点先 `click_index`；断句放宽至 `1.5s`；引入「停止→休眠→开始恢复」状态机与硬性防死循环 |
| `v0.4.0 → v0.4.1` | 串行语境纠错+决策增加首步延迟；纯控件树难处理无文字图标；自定义搜索框偶发输入失效 | 首步合并纠错与决策立省 `1~1.5s`；上线 Set-of-Mark 红框识图与自动降级；接入 Android 13+ 原生 IME 直写、窗口防误点与下拉磁贴 |

---

## 从源码构建

### 1. 环境要求
- JDK 17 或 JDK 21
- Android SDK（`compileSdk 34`、`minSdk 30`，推荐 Android 13+ 体验原生 IME 打字）

### 2. 拉取离线语音依赖（AAR 与 ONNX 模型）
仓库仅保留轻量源码，构建前运行一次拉取脚本（自动从 `k2-fsa/sherpa-onnx` 官方下载）：

**Windows (PowerShell):**
```powershell
.\scripts\setup-models.ps1
```

**macOS / Linux:**
```bash
chmod +x scripts/setup-models.sh
./scripts/setup-models.sh
```

### 3. 编译并安装到手机
```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

---

## 首次使用与国产 ROM 配置（OriginOS / MIUI / ColorOS）

1. **允许受限设置**：系统设置 → 应用管理 → **DroidSky** → 右上角更多 → **允许受限设置**（Android 13+ 侧载 APK 开启无障碍前必需）。
2. 打开 **DroidSky**，依次开启主页 4 项权限：**麦克风**、**无障碍服务（DroidSky 语音控屏服务）**、**悬浮窗**、**后台高耗电/电池白名单**。
3. 在模型配置区选择预设（**DeepSeek 文本** / **通义 VL 识图** / **Gemini 识图**），填入 API Key 并保存。
4. 点击 **启动后台语音**（或在下拉控制中心添加 **「语音控屏」** 磁贴一键启停），退到后台即可直接说话控屏。

> **隐私与安全边界**：API Key 仅保存在设备本地，无任何第三方遥测；涉及系统支付密码键盘、指纹/人脸验证及银行 `FLAG_SECURE` 页面时，Android 系统会自动隔离截屏与输入，DroidSky 会主动停止并交由用户本人确认。

---

## License

[MIT License](LICENSE)
