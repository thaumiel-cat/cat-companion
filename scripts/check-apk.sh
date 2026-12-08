#!/usr/bin/env bash
# Fails unless the APK is built for Android 17: targetSdk 37, compiled against API 37.
set -euo pipefail
apk="$1"
badging=$("${AAPT2:-aapt2}" dump badging "$apk")
echo "$badging" | grep -E "^package:|targetSdkVersion|minSdkVersion|sdkVersion"
echo "$badging" | grep -q "targetSdkVersion:'37'" || { echo "::error::$apk does not target API 37 (Android 17)"; exit 1; }
echo "$badging" | grep -q "compileSdkVersion='37'" || { echo "::error::$apk is not compiled against API 37 (Android 17)"; exit 1; }
