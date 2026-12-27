#!/usr/bin/env bash
# Host checks only. Compile the instrumentation APK without installing it.
set -euo pipefail
cd "$(dirname "$0")/.."

usage() {
    echo 'Usage: bash scripts/verify.sh quick|full [Gradle options...]' >&2
    exit 2
}
case ${1:-} in
    quick|full) mode=$1; shift ;;
    *) usage ;;
esac

# Catch an accidentally pasted task (especially connectedDebugAndroidTest).
# Pass values for other Gradle options as --option=value.
check_options() {
    while (( $# )); do
        case $1 in
            -I|--init-script|-P|--project-prop|-D|--system-prop|--max-workers|--console|-g|--gradle-user-home)
                (( $# >= 2 )) || usage
                shift ;;
            -*) ;;
            *) usage ;;
        esac
        shift
    done
}
check_options "$@"

gradle=${GRADLE_BIN:-./gradlew}
if [[ $mode == quick ]]; then
    exec "$gradle" "$@" :domain:test
fi

sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
aapt="$sdk/build-tools/35.0.0/aapt"
if [[ -z $sdk || ! -x $aapt ]]; then
    echo 'Set ANDROID_HOME to an SDK with Android Build Tools 35.0.0.' >&2
    exit 1
fi

bash scripts/test-device-preflight.sh
bash scripts/test-check-update.sh
python3 -B -m unittest discover -s scripts -p 'test_*.py'

"$gradle" "$@" --continue :domain:test :app:testDebugUnitTest :app:lintDebug \
    :app:assembleDebug :app:assembleDebugAndroidTest

apk=app/build/outputs/apk/debug/app-debug.apk
permissions=$("$aapt" dump permissions "$apk")
if [[ -z $permissions ]]; then
    echo 'Could not read permissions from the debug APK.' >&2
    exit 1
fi
if [[ $permissions == *android.permission.INTERNET* ]]; then
    echo 'The packaged app requests Internet access.' >&2
    exit 1
fi
echo 'Debug APK has no Internet permission.'
