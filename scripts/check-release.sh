#!/usr/bin/env bash
# Inspect the APK after R8, resource shrinking and manifest merging.
set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
apk=${1:-"$root/app/build/outputs/apk/release/app-release-unsigned.apk"}
tools="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Set ANDROID_HOME to your Android SDK}}/build-tools/35.0.0"

fail() {
    printf 'Release check failed: %s\n' "$*" >&2
    exit 1
}

[[ -s "$apk" ]] || fail "Missing APK at $apk. Run ./gradlew -PtouchGrassUnsigned :app:assembleRelease first."
[[ -x "$tools/aapt" && -x "$tools/zipalign" ]] || fail "Install Android Build Tools 35.0.0 in your SDK."

badging=$("$tools/aapt" dump badging "$apk")
permissions=$("$tools/aapt" dump permissions "$apk")
manifest=$("$tools/aapt" dump xmltree "$apk" AndroidManifest.xml)

[[ "$badging" != *application-debuggable* ]] || fail "The app is debuggable."
[[ "$permissions" != *android.permission.INTERNET* ]] || fail "The app requests Internet access."
[[ "$permissions" != *android.permission.WAKE_LOCK* ]] || fail "The app requests a wake lock."
[[ "$permissions" != *android.permission.QUERY_ALL_PACKAGES* ]] || fail "The app requests full package visibility."

receiver=org.touchgrass.nfcguard.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION
grep -Fxq "permission: $receiver" <<< "$permissions" ||
    fail "Missing AndroidX receiver permission declaration for Android 8–12."
grep -Fxq "uses-permission: name='$receiver'" <<< "$permissions" ||
    fail "Missing AndroidX receiver permission request for Android 8–12."

for entry in \
    "package: name='org.touchgrass.nfcguard'" \
    "application-label:'Touch Grass'" \
    "launchable-activity: name='com.andebugulin.nfcguard.ui.MainActivity'" \
    "sdkVersion:'26'" \
    "uses-permission: name='android.permission.NFC'" \
    "provides-component:'app-widget'" \
    "provides-component:'accessibility'"; do
    [[ "$badging" == *"$entry"* ]] || fail "Missing $entry"
done

for entry in \
    android.nfc.action.TAG_DISCOVERED \
    android.nfc.action.TECH_DISCOVERED \
    android.nfc.action.NDEF_DISCOVERED \
    android.intent.action.BOOT_COMPLETED \
    android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED \
    android.intent.action.MY_PACKAGE_REPLACED \
    android:fullBackupContent \
    android:dataExtractionRules; do
    [[ "$manifest" == *"$entry"* ]] || fail "Missing manifest entry $entry"
done

python3 "$root/scripts/check_nfc_filter.py" "$tools/aapt" "$apk" <<< "$manifest"
"$tools/zipalign" -c -P 16 4 "$apk" || fail "APK alignment check failed."
printf 'Release packaging checks passed for %s\n' "$apk"
grep -E '^(package|sdkVersion|targetSdkVersion):' <<< "$badging"
