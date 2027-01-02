#!/bin/bash
# Build signed release APKs into apks/: bash escape/release.sh new old c trace-c
#
# new is this commit and old is $OLD_COMMIT. Any other name is a patch in escape/builds over this commit: a build that
# is only tried out. trace-c is c with a second patch, which logs windows and each HOME. Only for these emulators.
# trial is owner with an id and a name of its own, to be installed beside the normal app. measure is owner without an answer to a
# ringing phone, ask-less never asks for the audio mode while something blocked is in view, cold-start makes room for an app that is still starting,
# empty-list sends no HOME while Android lists no windows at all for a moment, and no-rested is that without the HOME for an app
# that rests behind its cover for 5 s. trial-no-rested is no-rested with trial's id and name.
# trace-inside-4 only logs when it asks for a cover inside a window and when Android has that in the picture.
# The first line of a patch names the commit it was made from, and that is the one the results give for the build.
set -euo pipefail

key="$RUNNER_TEMP/throwaway.p12"
trap 'rm -f "$key"' EXIT
# The key is made here, for these APKs only, and never leaves this script.
export KEY_PASS="$(openssl rand -hex 24)"
keytool -genkeypair -keystore "$key" -storetype PKCS12 -storepass:env KEY_PASS -alias rig \
  -dname CN=rig -keyalg RSA -keysize 2048 -validity 2
signer=$(ls -d "$ANDROID_HOME"/build-tools/*/apksigner | sort -V | tail -n 1)
init="$PWD/.github/android-ci.init.gradle.kts"
mkdir -p apks

for build in "$@"; do
  tree="$RUNNER_TEMP/$build"
  mkdir "$tree"
  git archive "$([ "$build" = old ] && echo "$OLD_COMMIT" || echo HEAD)" | tar -x -C "$tree"
  for patch in $(case "${build#trace-}" in trial-no-rested) echo owner no-rested trial ;; trial | measure | ask-less | cold-start | empty-list | no-rested) echo owner ;; esac) "${build#trace-}" "$build"; do
    case "$patch" in new | old | trial-no-rested) ;; *) patch -N -p1 --fuzz=0 -d "$tree" < "escape/builds/$patch.patch" ;; esac
    [ "$patch" = "$build" ] && break
  done
  case "${build#trace-}" in
    new) git rev-parse HEAD ;;
    old) echo "$OLD_COMMIT" ;;
    *) sed -En '1s/^Commit ([0-9a-f]{40})$/\1/p' "escape/builds/$(sed -E 's/^(trace|trial)-//' <<< "$build").patch" | grep . ;;
  esac > "apks/$build-release.commit"
  # The same for the same code, whatever it is called and whenever it is built.
  (cd "$tree" && find app/src/main domain/src/main gradle ./*.gradle.kts ./*/build.gradle.kts -type f ! -path ./settings.gradle.kts |
    LC_ALL=C sort | xargs sha256sum | sha256sum | cut -c 1-16) > "apks/$build-release.source"
  (cd "$tree" && ./gradlew --init-script "$init" -PtouchGrassUnsigned :app:assembleRelease)
  "$signer" sign --ks "$key" --ks-pass env:KEY_PASS \
    --out "apks/$build-release.apk" "$tree/app/build/outputs/apk/release/app-release-unsigned.apk"
  # Turns the short names in a trace back into ours.
  case "$build" in trace-*) cp "$tree/app/build/outputs/mapping/release/mapping.txt" "apks/$build-release-mapping.txt" ;; esac
done
rm -f apks/*.idsig
ls -lR apks
