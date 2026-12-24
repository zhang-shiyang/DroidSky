> **English** | [简体中文](README.zh-CN.md)

# DroidSky

![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Platform](https://img.shields.io/badge/Android-11%2B%20%7C%20IME%20on%2013%2B-3DDC84?style=flat-square&logo=android&logoColor=white)
![Offline ASR](https://img.shields.io/badge/Offline%20ASR-Silero%20VAD%20%2B%20SenseVoice-0EA5E9?style=flat-square)
![Vision](https://img.shields.io/badge/Vision-Set--of--Mark%20%2B%20A11y%20Tree-F59E0B?style=flat-square)
![Build](https://img.shields.io/badge/Gradle-8.7-02303A?style=flat-square&logo=gradle&logoColor=white)
![License](https://img.shields.io/badge/License-MIT-blue?style=flat-square)

**DroidSky** is a standalone, vendor-neutral **Android background voice & screen-control AI Agent** built natively with **Kotlin + Jetpack Compose** (verified on real Android 16 hardware: iQOO Neo9 / OriginOS).

Unlike desktop-tethered open-source agents or locked-in subscription clients, DroidSky bundles an **on-device offline ASR pipeline (`sherpa-onnx` + `Silero VAD` + `SenseVoice-small int8`)**, **Accessibility UI tree extraction + Set-of-Mark red-box visual grounding**, **Android 13+ native IME direct input (`AccessibilityService.inputMethod`)**, and an **OpenAI-compatible multi-model action loop (DeepSeek / Qwen-VL / Gemini)** into a single Android APK.

> **Quick Links**: [Latest APK Release (`v0.4.1`)](https://github.com/zhang-shiyang/DroidSky/releases/latest) · [Features](#key-features) · [Architecture](#architecture) · [Build from Source](#build-from-source)

---

## Key Features

- **On-Device Offline Voice Pipeline (Zero System `SpeechRecognizer` Dependency)**:
  - Runs `AudioRecord (16kHz PCM)` → `Silero VAD` (`threshold=0.58`, `1.5s` natural pause segmentation, up to `18s` compound commands) → `SenseVoice-small (int8)` offline decoding via `sherpa-onnx`. Cold-start model load takes **~1.9s** with high accuracy on Chinese commands and app names.
  - Strictly scopes native C++ `Vad.release()` / `OfflineRecognizer.release()` to the audio coroutine `finally` block, eliminating cross-thread `SIGSEGV` crashes on service stop.
- **Merged First-Step Context Correction + Local Zero-Latency Short-Circuit**:
  - `LocalCommandRouter` executes deterministic commands (scroll, back, home, direct app launch) locally with zero network round-trips.
  - Complex tasks inject installed apps + live UI tree into step 1 of `DeepSeekClient.decideNextAction`, correcting ASR homophone errors and planning the first action in a **single API call (saving `1 ~ 1.5s` on step 1)**.
- **Dual-Track Screen Understanding (A11y Tree + Set-of-Mark Vision)**:
  - `UiTreeExtractor` extracts compact indexed controls `[N]` while masking `isPassword` fields.
  - In Vision mode, captures silent screenshots via Android 11+ `AccessibilityService.takeScreenshot()` and overlays **high-contrast Set-of-Mark red boxes & indices `[1][2][3]`**; automatically falls back to text-only A11y tree if the configured model returns HTTP 400 for `image_url`.
- **Android 13+ 3-Tier Reliable Text Input**:
  - **Priority 1 (Android 13+)**: Uses `flagInputMethodEditor` (`inputMethod.currentInputConnection.commitText()` + `performEditorAction()`) without polluting the clipboard.
  - **Priority 2 & 3**: Falls back to `ACTION_SET_TEXT` (with read-back verification) and clipboard `ACTION_PASTE`.
- **Safety Guardrails & Controls**:
  - **3-State Voice Lock (`Listening` / `Executing` / `Paused`)**: Ignores ambient speech during execution; saying "stop/pause" increments `sessionCounter`, cancels in-flight calls, and enters sleep until explicitly resumed.
  - **Stale-Window Guard (`windowGeneration`)**: Aborts outdated clicks if an ad or page transition occurs mid-thought, plus action-signature + screen-hash anti-loop detection.
  - **Quick Controls**: Draggable floating status orb + Android Quick Settings Tile (`VoiceQuickTileService`).

---

## Architecture

```mermaid
flowchart LR
    MIC["AudioRecord 16kHz<br/>(ForegroundService)"] --> VAD["Silero VAD<br/>(1.5s Segmentation)"]
    VAD --> ASR["SenseVoice-small int8<br/>(On-Device ASR)"]
    ASR --> FSM{"3-State Voice FSM<br/>Listening / Executing / Paused"}
    FSM -->|"Stop → Pause<br/>Start → Resume"| CTRL["sessionCounter E-Stop"]
    FSM -->|"New Command"| LOCAL{"LocalCommandRouter<br/>Local Shortcut?"}
    LOCAL -->|"Navigation / App Launch"| A11Y["AgentAccessibilityService"]
    LOCAL -->|"Multi-Step Task"| LOOP["AgentEngine + DeepSeekClient<br/>(Merged Step-1 Correction + Loop)"]
    A11Y -->|"UiTreeExtractor<br/>+ Set-of-Mark Screenshot"| LOOP
    LOOP -->|"JSON Action<br/>+ windowGeneration Guard"| A11Y
    A11Y -->|"Android 13+ IME<br/>/ Gestures / Clicks"| PHONE["Android Device"]
```

---

## Build from Source

### 1. Prerequisites
- JDK 17 or JDK 21
- Android SDK (`compileSdk 34`, `minSdk 30`; Android 13+ recommended for native IME input)

### 2. Fetch On-Device ASR Assets (`sherpa-onnx` AAR & ONNX Models)

**Windows (PowerShell):**
```powershell
.\scripts\setup-models.ps1
```

**macOS / Linux:**
```bash
chmod +x scripts/setup-models.sh
./scripts/setup-models.sh
```

### 3. Build & Install APK

```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

> **Privacy & Security**: API keys are stored strictly on-device with zero telemetry. Payment keyboards, biometric prompts, and `FLAG_SECURE` banking screens are automatically protected by Android and handed back to the user.

---

## License

[MIT License](LICENSE)
