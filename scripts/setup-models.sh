#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
LIBS_DIR="$ROOT_DIR/app/libs"
ASSETS_DIR="$ROOT_DIR/app/src/main/assets"
SV_DIR="$ASSETS_DIR/sherpa-sensevoice"

mkdir -p "$LIBS_DIR" "$ASSETS_DIR" "$SV_DIR"

if [ ! -f "$LIBS_DIR/sherpa-onnx-2.0.4.aar" ]; then
  echo "Downloading sherpa-onnx-2.0.4.aar..."
  curl -fL --progress-bar -o "$LIBS_DIR/sherpa-onnx-2.0.4.aar" \
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-2.0.4.aar"
fi

if [ ! -f "$ASSETS_DIR/silero_vad.onnx" ]; then
  echo "Downloading silero_vad.onnx..."
  curl -fL --progress-bar -o "$ASSETS_DIR/silero_vad.onnx" \
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
fi

if [ ! -f "$SV_DIR/model.int8.onnx" ]; then
  echo "Downloading SenseVoice-small int8..."
  TMP_DIR="$(mktemp -d)"
  trap 'rm -rf "$TMP_DIR"' EXIT
  curl -fL --progress-bar -o "$TMP_DIR/sensevoice.tar.bz2" \
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2"
  tar -xjf "$TMP_DIR/sensevoice.tar.bz2" -C "$TMP_DIR"
  SRC_DIR="$(find "$TMP_DIR" -mindepth 1 -maxdepth 1 -type d | head -n 1)"
  cp "$SRC_DIR/model.int8.onnx" "$SRC_DIR/tokens.txt" "$SV_DIR/"
fi

echo "All offline ASR assets are ready."
