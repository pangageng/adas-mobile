#!/usr/bin/env bash
# Pasang CustomAdasApp ke Topway TS10s via ADB wireless (port 44867) lalu jalankan.
# Pakai: ./scripts/install.sh [IP:PORT] [--build] [--release]
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEVICE="${1:-192.168.1.10:44867}"
PKG="com.customadas.teslakw"
BUILD=0; VARIANT=debug
for a in "$@"; do
  case "$a" in
    --build) BUILD=1 ;;
    --release) VARIANT=release ;;
  esac
done

if [ "$BUILD" = 1 ]; then
  task="assembleHeadunitDebug"; [ "$VARIANT" = release ] && task="assembleHeadunitRelease"
  (cd "$ROOT" && ./gradlew "$task")
fi

APK="$(ls -t "$ROOT"/app/build/outputs/apk/headunit/"$VARIANT"/*.apk 2>/dev/null | head -n1 || true)"
[ -n "$APK" ] || { echo "APK $VARIANT belum ada. Jalankan dengan --build."; exit 1; }

adb connect "$DEVICE"
[ "$(adb -s "$DEVICE" get-state 2>/dev/null)" = "device" ] || { echo "Perangkat $DEVICE tidak siap"; exit 1; }
ABI="$(adb -s "$DEVICE" shell getprop ro.product.cpu.abilist | tr -d '\r')"
echo "ABI perangkat: $ABI"
case "$ABI" in *armeabi-v7a*) ;; *) echo "PERINGATAN: perangkat tidak melaporkan armeabi-v7a";; esac

adb -s "$DEVICE" install -r -g "$APK"
adb -s "$DEVICE" shell am start -n "$PKG/com.customadas.MainActivity"
echo "Selesai. Pantau log: ./scripts/logcat_jni.sh $DEVICE"
