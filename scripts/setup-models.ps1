# Download sherpa-onnx Android AAR, Silero VAD, and SenseVoice-small (int8) models
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot

$libsDir = Join-Path $root "app\libs"
$assetsDir = Join-Path $root "app\src\main\assets"
$svDir = Join-Path $assetsDir "sherpa-sensevoice"

New-Item -ItemType Directory -Force -Path $libsDir, $assetsDir, $svDir | Out-Null

$aarPath = Join-Path $libsDir "sherpa-onnx-2.0.4.aar"
if (-not (Test-Path $aarPath)) {
    Write-Host "Downloading sherpa-onnx-2.0.4.aar..."
    curl.exe -fL --progress-bar -o $aarPath "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-2.0.4.aar"
}

$vadPath = Join-Path $assetsDir "silero_vad.onnx"
if (-not (Test-Path $vadPath)) {
    Write-Host "Downloading silero_vad.onnx..."
    curl.exe -fL --progress-bar -o $vadPath "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
}

$svModel = Join-Path $svDir "model.int8.onnx"
if (-not (Test-Path $svModel)) {
    Write-Host "Downloading SenseVoice-small int8..."
    $tmp = Join-Path $env:TEMP "droidsky_sensevoice"
    if (Test-Path $tmp) { Remove-Item -Recurse -Force $tmp }
    New-Item -ItemType Directory -Force -Path $tmp | Out-Null
    $tarFile = Join-Path $tmp "sensevoice.tar.bz2"
    curl.exe -fL --progress-bar -o $tarFile "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2"
    tar -xjf $tarFile -C $tmp
    $extracted = Get-ChildItem $tmp -Directory | Select-Object -First 1
    Copy-Item (Join-Path $extracted.FullName "model.int8.onnx") $svDir -Force
    Copy-Item (Join-Path $extracted.FullName "tokens.txt") $svDir -Force
    Remove-Item -Recurse -Force $tmp
}

Write-Host "All offline ASR assets are ready."
