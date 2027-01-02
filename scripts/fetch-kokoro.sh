#!/usr/bin/env bash
# Fetches the neural voice (Kokoro-82M, int8) and the sherpa-onnx Android runtime, and places them where Gradle
# packs them. Nothing downloaded here is committed to git (see .gitignore). Decision D-015.
#
#   app/libs/sherpa-onnx-<version>.aar            runtime (Apache-2.0; bundles espeak-ng, GPL-3.0 — see D-015)
#   app/src/main/assets/tts/kokoro/               model.int8.onnx, voices.bin, tokens.txt, espeak-ng-data/, licenses/
#
# Every download is verified against a pinned SHA-256; the build fails if a hash differs.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SHERPA_VERSION="1.12.40"   # last line that still ships the espeak-ng phonemizer Hindi needs (v2.x removed it)
AAR_SHA256="a7699d6a2e638a38791b2459cb0099c7577e6e5fca6b8ae916742c872a618b82"
MODEL_ARCHIVE="kokoro-int8-multi-lang-v1_0"
MODEL_ARCHIVE_SHA256="986f8279096a8feeba7debbb229c9d878cb52caed46ad53279b2a0557bf121d7"
BASE="https://github.com/k2-fsa/sherpa-onnx/releases/download"

LIBS="$ROOT/app/libs"
ASSETS="$ROOT/app/src/main/assets/tts/kokoro"
WORK="$ROOT/build/kokoro-work"

verify() { # file expected-sha256
  local actual
  actual="$(sha256sum "$1" | cut -d' ' -f1)"
  if [ "$actual" != "$2" ]; then
    echo "SHA-256 mismatch for $1" >&2
    echo "  expected $2" >&2
    echo "  actual   $actual" >&2
    exit 1
  fi
}

mkdir -p "$LIBS" "$ASSETS" "$WORK"

AAR="$LIBS/sherpa-onnx-$SHERPA_VERSION.aar"
if [ ! -f "$AAR" ] || [ "$(sha256sum "$AAR" | cut -d' ' -f1)" != "$AAR_SHA256" ]; then
  echo "Fetching sherpa-onnx $SHERPA_VERSION runtime"
  curl -fsSL --retry 3 -o "$AAR" "$BASE/v$SHERPA_VERSION/sherpa-onnx-$SHERPA_VERSION.aar"
fi
verify "$AAR" "$AAR_SHA256"

if [ ! -f "$ASSETS/model.int8.onnx" ] || [ ! -f "$ASSETS/voices.bin" ] || [ ! -d "$ASSETS/espeak-ng-data" ]; then
  echo "Fetching Kokoro voice model"
  ARCHIVE="$WORK/$MODEL_ARCHIVE.tar.bz2"
  curl -fsSL --retry 3 -o "$ARCHIVE" "$BASE/tts-models/$MODEL_ARCHIVE.tar.bz2"
  verify "$ARCHIVE" "$MODEL_ARCHIVE_SHA256"
  tar -xjf "$ARCHIVE" -C "$WORK"
  SRC="$WORK/$MODEL_ARCHIVE"
  rm -rf "$ASSETS"
  mkdir -p "$ASSETS/licenses"
  # Only what Hindi + English need. The Chinese lexicons, FSTs and jieba dictionary (about 20 MB) are left out.
  cp "$SRC/model.int8.onnx" "$SRC/voices.bin" "$SRC/tokens.txt" "$ASSETS/"
  cp -r "$SRC/espeak-ng-data" "$ASSETS/espeak-ng-data"
  cp "$SRC/README.md" "$ASSETS/licenses/kokoro-README.md" || true
fi

# Licence notices shipped with the app (Kokoro weights: Apache-2.0; sherpa-onnx: Apache-2.0; espeak-ng: GPL-3.0).
cat > "$ASSETS/licenses/NOTICE.txt" <<'EOF'
JARVIS neural voice
- Kokoro-82M weights (hexgrad/Kokoro-82M): Apache-2.0
- sherpa-onnx runtime (k2-fsa/sherpa-onnx): Apache-2.0
- espeak-ng phonemizer and data (bundled inside sherpa-onnx): GPL-3.0-or-later
Sources: https://huggingface.co/hexgrad/Kokoro-82M , https://github.com/k2-fsa/sherpa-onnx , https://github.com/espeak-ng/espeak-ng
EOF

( cd "$ASSETS" && sha256sum model.int8.onnx voices.bin tokens.txt ) > "$ASSETS/licenses/SHA256SUMS.txt"
echo "Kokoro ready:"
du -sh "$ASSETS" "$AAR"
cat "$ASSETS/licenses/SHA256SUMS.txt"
