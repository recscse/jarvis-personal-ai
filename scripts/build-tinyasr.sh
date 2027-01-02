#!/usr/bin/env bash
# Builds Telegram's TinyASR (Apache-2.0) for Android and fetches the speech models the app bundles.
# Outputs (git-ignored):  app/native-libs/<abi>/libtinyasr.a   and   app/src/main/assets/asr/*
# Needs: rustup/cargo, git, curl, gunzip. Run from anywhere; used by CI and usable locally.
set -euo pipefail

TINYASR_COMMIT="8fe38ebb62eb4a3e20956a19eebe41331d333bcf"   # dkaraush/tinyasr, Apache-2.0 (relicensed 2026-12-29)
HF="https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="${TINYASR_WORK:-$ROOT/build/tinyasr-src}"
LIBS="$ROOT/app/native-libs"
ASSETS="$ROOT/app/src/main/assets/asr"

rustup update stable >/dev/null 2>&1 || true
mkdir -p "$WORK" "$LIBS" "$ASSETS"

if [ ! -d "$WORK/.git" ]; then
  git init -q "$WORK"
  git -C "$WORK" remote add origin https://github.com/dkaraush/tinyasr.git
fi
git -C "$WORK" fetch -q --depth 1 --filter=blob:none origin "$TINYASR_COMMIT"
git -C "$WORK" sparse-checkout init --no-cone
git -C "$WORK" sparse-checkout set /src /include /Cargo.toml /LICENSE /README.md
git -C "$WORK" checkout -q FETCH_HEAD
echo "tinyasr at $(git -C "$WORK" rev-parse HEAD)"

declare -A TARGETS=( [arm64-v8a]=aarch64-linux-android [x86_64]=x86_64-linux-android )
for abi in "${!TARGETS[@]}"; do
  target="${TARGETS[$abi]}"
  rustup target add "$target"
  (cd "$WORK" && cargo build --release --features c-api --target "$target")
  mkdir -p "$LIBS/$abi"
  cp "$WORK/target/$target/release/libtinyasr.a" "$LIBS/$abi/libtinyasr.a"
done
mkdir -p "$ROOT/app/src/main/cpp/include"
cp "$WORK/include/tinyasr.h" "$ROOT/app/src/main/cpp/include/tinyasr.h"

fetch() {  # fetch <remote-name.gz> <local-name>
  if [ ! -s "$ASSETS/$2" ]; then
    curl -fL --retry 4 --retry-delay 5 -o "$ASSETS/$2.gz" "$HF/$1"
    gunzip -f "$ASSETS/$2.gz"
  fi
  echo "$(sha256sum "$ASSETS/$2" | cut -d' ' -f1)  $2"
}
{
  fetch en.tzf.gz          en.tzf
  fetch hi-mr-ur.tzf.gz    hi.tzf
  fetch silero_vad.onnx.gz silero_vad.onnx
} | tee "$ASSETS/SHA256SUMS.txt"

# Licence notices for what is bundled.
mkdir -p "$ASSETS/licenses"
cp "$WORK/LICENSE" "$ASSETS/licenses/tinyasr-LICENSE-Apache-2.0.txt"
echo "TinyASR engine and models: Apache-2.0, Telegram Messenger / dkaraush. Silero VAD: MIT, Silero Team." > "$ASSETS/licenses/NOTICE.txt"
ls -la "$ASSETS"
