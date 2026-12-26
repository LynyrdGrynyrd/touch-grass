#!/usr/bin/env bash
# Run with bash. The function below takes precedence over any installed adb.
set -euo pipefail
cd "$(dirname "$0")"

adb() {
    case "$*" in
        "get-state") echo "${device_state:-device}" ;;
        "shell getprop ro.build.version.sdk") echo 34 ;;
        "shell pm path org.touchgrass.nfcguard") echo "${package_path:-package:/data/app/base.apk}" ;;
        "shell pm list instrumentation org.touchgrass.nfcguard")
            printf 'instrumentation:org.touchgrass.nfcguard.test/androidx.test.runner.AndroidJUnitRunner (target=%s)\r\n' "${target:-org.touchgrass.nfcguard}" ;;
        "shell pm list features") printf 'feature:android.hardware.%s\r\n' "${hardware:-nfc}" ;;
        "shell appops get org.touchgrass.nfcguard GET_USAGE_STATS") echo "Uid mode: GET_USAGE_STATS: ${usage:-allow}; time=+1h" ;;
        "shell appops get org.touchgrass.nfcguard SYSTEM_ALERT_WINDOW") echo "SYSTEM_ALERT_WINDOW: allow" ;;
        "shell dumpsys deviceidle whitelist =org.touchgrass.nfcguard") echo true ;;
        "shell settings get secure enabled_accessibility_services")
            echo "private.app/.Other:org.touchgrass.nfcguard/com.andebugulin.nfcguard.service.ForegroundDetectorService${suffix:-}" ;;
        "shell settings get secure accessibility_enabled") echo 1 ;;
        "shell settings get global hidden_api_policy") echo null ;;
        *) echo "Unexpected command: $*" >&2; exit 99 ;;
    esac
}

check() {
    local code=0 output
    local expected=$1 message=$2
    shift 2
    output=$(source ./device-preflight.sh "$@" 2>&1) || code=$?
    if [[ $code != "$expected" || $output != *"$message"* || $output == *private.app* ]]; then
        printf 'Expected exit %s with "%s", got %s\n%s\n' "$expected" "$message" "$code" "$output" >&2
        exit 1
    fi
}

check 0 "Device checks passed"
device_state=offline check 1 "Connect one authorized phone"
package_path=missing check 1 "Touch Grass is missing"
hardware=nfc.hce check 1 "No NFC hardware reported"
usage=ignore check 0 "App and test runner installed" --installed
target=wrong.package check 1 "Matching runner missing" --installed
target=wrong.package check 1 "Matching runner missing"
usage=ignore check 1 "GET_USAGE_STATS"
suffix=Other check 1 "accessibility service"
echo "Device preflight fixtures passed."
