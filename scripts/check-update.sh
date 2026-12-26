#!/usr/bin/env bash
# Compare two local APKs. No signing key, network or device access required.
set -euo pipefail
[[ $# == 2 ]] || { echo "Usage: $0 previous-signed.apk candidate-signed.apk" >&2; exit 2; }
tools="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Set ANDROID_HOME}}/build-tools/35.0.0"
base=$(cd "$(dirname "$0")" && pwd)
fail() { printf 'Update check failed: %s\n' "$1" >&2; exit 1; }
"$base/check-release.sh" "$2"
inspect() {
    local info cert
    info=$("$tools/aapt" dump badging "$1")
    [[ "$info" != *application-debuggable* ]] || fail "Do not use a debug build."
    [[ "$info" =~ ^package:\ name=\'org\.touchgrass\.nfcguard\'\ versionCode=\'([0-9]+)\' ]] || fail "Unexpected app or version."
    code=${BASH_REMATCH[1]}
    cert=$("$tools/apksigner" verify --print-certs "$1") || fail "A signed APK is required."
    [[ "$cert" != *"CN=Android Debug"* ]] || fail "A debug certificate is unsuitable for distribution."
    fingerprint=$(sed -nE 's/^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-f]{64})$/\1/p' <<< "$cert")
    [[ "$fingerprint" =~ ^[0-9a-f]{64}$ ]] || fail "Expected one verified signer per APK."
}
inspect "$1"
old_code=$code
old_signer=$fingerprint
inspect "$2"
[[ "$old_signer" == "$fingerprint" ]] || fail "Signer differs. Check the expected signing identity before testing."
((10#$code > 10#$old_code)) || fail "The version code must increase."
printf 'Matched the previous signer. Version code %s → %s. Test the update on a dedicated phone.\n' "$old_code" "$code"
