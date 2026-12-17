#!/usr/bin/env bash
# Pobiera bibliotekę sherpa-onnx (.aar) i modele, a potem wgrywa modele na telefon przez adb.
# Użycie:  ./scripts/setup.sh [tiny|base|small|turbo]      (domyślnie: small)
set -euo pipefail
cd "$(dirname "$0")/.."

SHERPA_VER="${SHERPA_VER:-2.0.4}"
MODEL="${1:-small}"
PKG="pl.jacek.tlumacz"
GH="https://github.com/k2-fsa/sherpa-onnx/releases/download"
WORK="build-models"
mkdir -p "$WORK" app/libs

# 1) Biblioteka
AAR="app/libs/sherpa-onnx-${SHERPA_VER}.aar"
if [ ! -f "$AAR" ]; then
  echo ">> Pobieram sherpa-onnx ${SHERPA_VER} (.aar)"
  curl -fL -o "$AAR" "$GH/v${SHERPA_VER}/sherpa-onnx-${SHERPA_VER}.aar" || {
    rm -f "$AAR"
    echo "!! Nie znalazłem .aar w wydaniu v${SHERPA_VER}. Sprawdź nazwę pliku na"
    echo "   https://github.com/k2-fsa/sherpa-onnx/releases i ustaw SHERPA_VER=..."
    exit 1
  }
fi

# 2) Modele
[ -f "$WORK/silero_vad.onnx" ] || curl -fL -o "$WORK/silero_vad.onnx" "$GH/asr-models/silero_vad.onnx"

case "$MODEL" in
  tiny|base|small|medium) NAME="sherpa-onnx-whisper-$MODEL" ;;
  turbo) NAME="sherpa-onnx-whisper-turbo" ;;
  *) echo "Nieznany model: $MODEL"; exit 1 ;;
esac
if [ ! -d "$WORK/$NAME" ]; then
  echo ">> Pobieram $NAME"
  curl -fL -o "$WORK/$NAME.tar.bz2" "$GH/asr-models/$NAME.tar.bz2"
  tar xjf "$WORK/$NAME.tar.bz2" -C "$WORK"
  rm "$WORK/$NAME.tar.bz2"
fi

# 3) Na telefon (tylko pliki int8 + tokens, żeby było mniej)
if ! command -v adb >/dev/null; then
  echo ">> Brak adb. Skopiuj ręcznie:"
  echo "   $WORK/silero_vad.onnx           → Android/data/$PKG/files/models/"
  echo "   $WORK/$NAME/*int8.onnx, *tokens.txt → Android/data/$PKG/files/models/whisper/"
  exit 0
fi
DST="/sdcard/Android/data/$PKG/files/models"
adb shell rm -rf "$DST/whisper"
adb shell mkdir -p "$DST/whisper"
adb push "$WORK/silero_vad.onnx" "$DST/"
for f in "$WORK/$NAME"/*int8.onnx "$WORK/$NAME"/*tokens.txt; do
  adb push "$f" "$DST/whisper/"
done
echo ">> Gotowe. Modele są w $DST"
