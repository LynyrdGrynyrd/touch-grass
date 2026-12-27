#!/usr/bin/env bash
# Build the two debug pairs with the same local debug key. This never invokes ADB.
set -euo pipefail

[[ $# -eq 1 && $1 == /* && ! -e $1 ]] || {
    echo 'Usage: bash scripts/build-emulator-upgrade.sh /absolute/path/to/new-baseline-directory' >&2
    exit 2
}
baseline=$1
case "${TG_BASELINE:-31}" in
    31) revision=93dbc3db060baba126690528b7e9cd2a3b19f833 ;;
    36) revision=9887135d79d3d66b5bd9e79e3a486b496212695e ;;
    *) echo 'TG_BASELINE must be 31 or 36.' >&2; exit 2 ;;
esac
fixture=app/src/androidTest/java/com/andebugulin/nfcguard/EmulatorUpgradeTest.kt
cd "$(dirname "$0")/.."
mkdir "$baseline"
git archive "$revision" | tar -x -C "$baseline"
# Backport the test alone. The app code and its persistence format stay at the baseline.
cp "$fixture" "$baseline/$fixture"

build_debug_pair() {
    ./gradlew --init-script .github/android-ci.init.gradle.kts \
        :app:assembleDebug :app:assembleDebugAndroidTest
}
(cd "$baseline" && build_debug_pair)
build_debug_pair
