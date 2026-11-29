#!/usr/bin/env bash
set -euo pipefail
adb install -r apk/app-x86_64-debug.apk
adb install -r test-apk/*.apk
args=()
if [[ ${1:-29} == 34 ]]; then
    args=(-e class 'com.metavault.cleaner.TransformDeviceTest#optInFitsImagesToMeasuredBytesAndKeepsLosslessAlpha')
fi
result=$(adb shell am instrument -w -r "${args[@]}" com.metavault.cleaner.test/androidx.test.runner.AndroidJUnitRunner)
echo "$result"
if ! grep -Eq 'OK \([0-9]+ tests?\)' <<<"$result"; then
    echo "::error::$(echo "$result" | tail -c 3000 | tr '\n' ' ')"
    exit 1
fi
if [[ ${1:-29} == 34 ]]; then
    adb logcat -d -s MetaVaultImageTest:I
else
    python3 android/qa/transform_save_smoke.py
fi
