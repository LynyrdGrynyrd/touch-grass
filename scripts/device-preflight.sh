#!/usr/bin/env bash
# Read-only checks for the dedicated instrumented-test phone. adb honors ANDROID_SERIAL.
set -euo pipefail

package=org.touchgrass.nfcguard
runner="$package.test/androidx.test.runner.AndroidJUnitRunner"
service="$package/com.andebugulin.nfcguard.service.ForegroundDetectorService"

fail() {
    printf 'FAIL  %s\n' "$1" >&2
    exit 1
}

[[ $# -eq 0 || ( $# -eq 1 && ${1:-} == --installed ) ]] ||
    fail "Usage: bash scripts/device-preflight.sh [--installed]"

# Do not print ADB output: it can include serials, app names and service lists.
command -v adb >/dev/null || fail "Install Android SDK Platform Tools and put adb on PATH."
[[ "$(adb get-state 2>/dev/null)" == device ]] ||
    fail "Connect one authorized phone or select it with ANDROID_SERIAL."

read_device() {
    adb shell "$@" 2>/dev/null | tr -d '\r'
}

sdk=$(read_device getprop ro.build.version.sdk) || fail "Cannot read the Android version."
[[ $sdk =~ ^[0-9]+$ && $sdk -ge 26 ]] || fail "Touch Grass needs Android API 26 or newer."
printf 'OK    Android API %s\n' "$sdk"

[[ "$(read_device pm path "$package")" == package:* ]] ||
    fail "Touch Grass is missing. Install the debug app on the dedicated test phone."
instruments=$(read_device pm list instrumentation "$package") || fail "Cannot query the test runner."
grep -Fxq "instrumentation:$runner (target=$package)" <<< "$instruments" ||
    fail "Matching runner missing. Install the androidTest APK built alongside the debug app."
echo "OK    App and test runner installed"
if [[ ${1:-} == --installed ]]; then
    exit 0
fi

problems=0
missing() {
    printf 'FAIL  %s\n' "$1" >&2
    problems=$((problems + 1))
}

features=$(read_device pm list features) || fail "Cannot query device features."
grep -Fxq 'feature:android.hardware.nfc' <<< "$features" ||
    missing "No NFC hardware reported. Use an NFC phone for the physical suite."

for op in GET_USAGE_STATS SYSTEM_ALERT_WINDOW; do
    result=$(read_device appops get "$package" "$op") || result=
    [[ $result =~ (^|[[:space:]])$op:[[:space:]]+allow([[:space:]]|\;|$) ]] ||
        missing "Could not confirm $op. Check special app access in Android settings."
done
[[ "$(read_device dumpsys deviceidle whitelist "=$package")" == true ]] ||
    missing "Could not confirm the battery exemption. Check battery settings for Touch Grass."
services=$(read_device settings get secure enabled_accessibility_services) || services=
[[ ":$services:" == *":$service:"* && "$(read_device settings get secure accessibility_enabled)" == 1 ]] ||
    missing "Enable the Touch Grass accessibility service on the test phone."

if (( sdk >= 28 )) && [[ "$(read_device settings get global hidden_api_policy)" != 1 ]]; then
    echo "NOTE  Simulated taps may be unavailable. MockNfcTagProbeTest checks compatibility."
fi

(( problems == 0 )) || fail "Resolve the $problems device issue(s) above before instrumentation."
echo "OK    Device checks passed. Keep the phone awake and unlocked, with the app in English."
echo "      No tests were run. Verify physical taps and app blocking separately."
