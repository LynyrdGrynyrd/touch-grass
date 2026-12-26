#!/usr/bin/env bash
# Put a connected device into the state the instrumented suite expects.
#
# For a dedicated test phone only. This changes device settings. See TESTS.md
# for the read-only preflight and for restoring the original settings.
#
# Usage: bash scripts/grant-test-permissions.sh
set -euo pipefail
PKG=org.touchgrass.nfcguard
SVC="$PKG/com.andebugulin.nfcguard.service.ForegroundDetectorService"

# A similarly named beta or the test APK by itself is not a test setup.
bash "$(dirname "$0")/device-preflight.sh" --installed
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r')

adb shell appops set "$PKG" GET_USAGE_STATS allow
adb shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow
if (( SDK >= 33 )); then
    adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS
fi
adb shell dumpsys deviceidle whitelist "+$PKG" >/dev/null

# Append to the accessibility list — never replace it, or other apps'
# accessibility services get silently switched off.
EXISTING=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')
[ "$EXISTING" = "null" ] && EXISTING=""
case ":$EXISTING:" in
  *":$SVC:"*) ;;
  *) adb shell settings put secure enabled_accessibility_services \
       "$([ -n "$EXISTING" ] && echo "$EXISTING:$SVC" || echo "$SVC")" ;;
esac
adb shell settings put secure accessibility_enabled 1

# Simulated NFC taps need android.nfc.Tag.createMockTag, which is @hide: the
# non-SDK-interface blocklist hides it from reflection entirely (getDeclaredMethods
# does not even list it) until this policy is relaxed. 1 = allow all.
# Restore the device default afterwards with:
#   adb shell settings delete global hidden_api_policy
adb shell settings put global hidden_api_policy 1

adb shell input keyevent KEYCODE_WAKEUP

bash "$(dirname "$0")/device-preflight.sh"
