# Checking a Touch Grass release

## Build without a signing key

Use JDK 21, Python 3.9+ and set `ANDROID_HOME` to an SDK containing Platform 36 and Build Tools 35.0.0. From the repository root, run the [debug checks](../TESTS.md) and then run the same release check as [CI](../.github/workflows/android.yml).

```sh
./gradlew -PtouchGrassUnsigned :app:assembleRelease
scripts/check-release.sh
```

The presence of `-PtouchGrassUnsigned` skips the project's local release signing configuration. R8 and resource shrinking remain enabled. The output is `app/build/outputs/apk/release/app-release-unsigned.apk`. Android requires a signature to install an APK. CI retains test and lint reports and never publishes an APK.

The script checks the packaged app’s identity, launcher, minimum Android version, NFC actions, widget, accessibility service, restart actions, the AndroidX receiver permission on older Android versions, backup rule references and ZIP alignment. It rejects debuggable builds, Internet access, wake lock permission and full package visibility. The [NFC resource check](../scripts/check_nfc_filter.py) follows the compiled metadata reference through resource shrinking and verifies each supported technology has an independent filter. These checks establish what is packaged. A device test still needs to confirm NFC dispatch, blocking, persistence and recovery.

## Compare two builds

For the same committed revision, make a fresh source archive with `git archive`, extract it into an empty directory, and repeat the unsigned build there with the same SDK, JDK and Gradle wrapper. Run the packaging checks on each output. Compare unsigned APKs with `cmp` and record both SHA-256 values. When they differ, compare ZIP entries, resources and DEX content before attributing the change to a signer. Repeating on one host cannot establish reproducibility across hosts. See the [beta 36 rehearsal and distribution constraints](research-review.md#distribution).

## Prepare an update

1. Confirm the application ID remains `org.touchgrass.nfcguard`. Before distribution, give the candidate a new `versionName` and a `versionCode` greater than the last distributed build in [app/build.gradle.kts](../app/build.gradle.kts).
2. Use the existing owner-controlled signer for in-place updates. Keep the keystore outside the checkout and back it up securely. The Gradle release configuration reads `KEYSTORE_FILE` (prefer an absolute path), `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` from the untracked root `local.properties`. Keep credentials out of Git, logs and issue reports.
3. Run the following locally with the unsigned flag omitted. Missing or incomplete signing settings can produce only an unsigned APK, so verify the actual file from this build.

```sh
./gradlew :app:assembleRelease
apk=app/build/outputs/apk/release/app-release.apk
scripts/check-release.sh "$apk"
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose --print-certs "$apk"
```

4. Compare the signer certificate SHA-256 fingerprint with the previous trusted APK using the same `apksigner` command. A different debug or personal signer can prevent an update. Keep the existing install intact if the signer is unexpected.
5. On a dedicated phone, export a private configuration backup. Test an update from the previous signed version with `adb install -r "$apk"`. Verify that the paired tag, settings, statistics and schedules survive. Run the [physical smoke test](../TESTS.md#physical-smoke-test), restart the phone, and repeat the tap cycle after unlocking. Test a fresh installation separately.
6. Record the source commit, version, device and Android version, and observed results. Archive the exact APK and its matching `app/build/outputs/mapping/release/mapping.txt` privately for diagnosing crashes. Exclude personal app lists and tag identifiers from shared reports.

## Candidate 36

This candidate uses version code 36 and version name `1.3.4-touchgrass.10`. Confirm the prior distributed APK really has a lower code. Build with the existing owner signing identity and keep both APKs local. Run the signed update check with the trusted previous release first.

```sh
scripts/check-update.sh "$PREVIOUS_SIGNED_APK" app/build/outputs/apk/release/app-release.apk
```

This verifies the release package, both APK signatures, matching single-signer fingerprints and a strictly higher version code. It rejects debug builds, standard Android debug certificates and signing-key changes. Signing-key rotation needs its own migration review. An unsigned build or the CI fixture run cannot verify the owner's signer. The script never signs, installs or publishes anything.

Before a pilot, follow the [phone matrix](../TESTS.md#candidate-36-phone-pilot) including an update with a real paired sticker. Use the first signed build only for a small opt-in group. Pause distribution immediately on a lockout, lost pairing, lost data, unexpected unlock or premature success signal. Keep the installed app and private backup intact. Prepare and verify a forward fix with the same signer and a higher version code. Uninstalling can erase local history.
