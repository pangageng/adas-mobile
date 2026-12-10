#!/usr/bin/env bash
# Uji layar Android Auto di emulator (dipanggil workflow aa-test.yml). Hasil di folder aa-out/.
set -u
OUT=aa-out
mkdir -p "$OUT"
APP=app/build/outputs/apk/phone/debug/app-phone-debug.apk
TEST=app/build/outputs/apk/androidTest/phone/debug/app-phone-debug-androidTest.apk
PKG=com.adasmobile.app

adb wait-for-device
adb shell getprop ro.product.cpu.abilist | tee "$OUT/abi.txt"
adb shell getprop ro.dalvik.vm.native.bridge | tee -a "$OUT/abi.txt"
adb install -r -g "$APP" || exit 1
adb install -r -g "$TEST" || exit 1
for p in CAMERA ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION POST_NOTIFICATIONS; do
  adb shell pm grant $PKG android.permission.$p 2>/dev/null || true
done
adb shell svc power stayon false
adb logcat -c
adb shell am instrument -w -r -e class com.customadas.car.CarDisplayTest \
  $PKG.test/androidx.test.runner.AndroidJUnitRunner | tee "$OUT/instrument.txt"
status=0
grep -q "FAILURES!!!\|INSTRUMENTATION_FAILED\|Process crashed" "$OUT/instrument.txt" && status=1
grep -q "^OK (" "$OUT/instrument.txt" || status=1

adb pull /sdcard/Android/data/$PKG/files/aa-test "$OUT/" || true
adb logcat -d -v threadtime > "$OUT/logcat.txt" || true
adb logcat -d -b crash > "$OUT/crash.txt" || true
# Apakah aplikasi Android Auto (host Google) ada di image emulator ini?
adb shell pm list packages | grep -i "gearhead\|projection" > "$OUT/android_auto_host.txt" || echo "tidak ada" > "$OUT/android_auto_host.txt"
adb shell dumpsys package com.google.android.projection.gearhead > "$OUT/android_auto_host_dump.txt" 2>&1 || true
ls -la "$OUT" "$OUT/aa-test" || true
exit $status
