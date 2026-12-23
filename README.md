# DroidSky

**An open-source, model-agnostic Android voice & screen agent — control your Android phone hands-free in the background.**

DroidSky 是一款面向原生 Android 手机的开源后台语音控屏助手：启动后常驻后台，**内置高精度离线中文语音识别（Silero VAD + 阿里 SenseVoice）**，结合 **无障碍控件树 + Set-of-Mark 红框视觉识图 + 任意 OpenAI 兼容大模型（DeepSeek / 通义千问 VL / Gemini / OpenRouter 等）**，直接听懂你的自然语言指令并跨 App 自动完成打开、搜索、点击、输入、滑动与下单等操作。

---

## 核心特性

- **纯手机单机运行，不绑定厂商**：不需要电脑、不需要 \$200/月订阅，支持 DeepSeek、通义百炼（Qwen-VL）、OpenRouter（Gemini / Claude / GPT）及任意 OpenAI 兼容网关。
- **内置离线高精度语音引擎**：采用 `sherpa-onnx` + `Silero VAD` + `SenseVoice-small (int8)`，完全不依赖手机自带系统语音服务，支持 1.5 秒自然停顿断句与可选唤醒词。
- **首步合并语境纠错 + 本地快捷短路**：
  - 常用口令（下滑、上滑、返回、回桌面、打开已装应用）**零网络请求秒级执行**；
  - 复杂指令在第 1 步合并完成「同音错字语境修复（结合当前屏幕与已装应用列表）」与「首步动作规划」，立省一整轮网络往返。
- **双轨看屏：无障碍树 + Set-of-Mark 红框识图**：
  - 默认提取精简无障碍控件树（自动屏蔽密码框）；
  - 开启视觉识图后，通过 Android 11+ 免弹窗 `AccessibilityService.takeScreenshot()` 自动为可点击控件绘制红框与数字角标 `[1][2][3]`，多模态模型可直接报号精准点击；若当前模型不支持图片则自动无缝降级。
- **Android 13+ 原生输入法级打字**：
  - 优先通过 `AccessibilityService.inputMethod` (`commitText` + `performEditorAction`) 直接输入并提交搜索，不污染剪贴板；自动兜底 `ACTION_SET_TEXT` 与剪贴板粘贴。
- **可控、防误触、随时急停**：
  - **执行期语音锁定**：任务进行中忽略其他说话与环境杂音，只有喊「停 / 停止 / 取消 / 别动」才打断；
  - **暂停休眠状态机**：喊停后进入休眠态，忽略一切后续对话，直到明确说「开始 / 继续」或点击悬浮条/快捷磁贴恢复；
  - **弹窗防误点护栏**：模型思考期间若突然弹出广告或跳转页面，自动拦截过期点击并重新读屏；
  - **系统下拉快捷磁贴**：支持在控制中心一键启停或恢复。

---

## 架构概览

```mermaid
flowchart LR
    MIC[AudioRecord 16kHz] --> VAD[Silero VAD 断句]
    VAD --> ASR[SenseVoice-small 离线识别]
    ASR --> LOCK{状态机<br/>休眠 / 执行锁定?}
    LOCK -->|急停/恢复| STATE[暂停 / 恢复]
    LOCK -->|正常指令| LOCAL{本地快捷短路?}
    LOCAL -->|命中| A11Y[AgentAccessibilityService]
    LOCAL -->|复杂任务| LOOP[DeepSeek / 多模态循环]
    A11Y -->|控件树 + Set-of-Mark 截图| LOOP
    LOOP -->|JSON 动作 + 防误点护栏| A11Y
    A11Y -->|原生 IME / 手势 / 点击| PHONE[Android 手机]
```

---

## 从源码构建

### 1. 环境要求
- JDK 17 或 JDK 21
- Android SDK（`compileSdk 34` / `minSdk 30`，推荐 Android 13+ 体验原生 IME 打字）

### 2. 下载离线语音依赖（AAR 与 ONNX 模型）
仓库不包含大型二进制文件，克隆后先运行一次下载脚本：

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
3. 在模型配置区选择预设（如 **DeepSeek 文本** / **通义 VL 识图** / **Gemini 识图**），填入 API Key 并保存。
4. 点击 **启动后台语音**（或从系统下拉控制中心添加「语音控屏」磁贴一键启动），退到后台即可直接说出指令。

> **安全说明**：涉及支付密码、指纹/人脸验证及银行安全页面时，Android 系统会自动启用防截屏与输入隔离保护，DroidSky 会自动停止并交由你本人确认。

---

## License

[MIT License](LICENSE)
