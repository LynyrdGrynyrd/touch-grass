# Checking a Touch Grass release

## Build without a signing key

Use JDK 21 and set `ANDROID_HOME` to an SDK containing Platform 36 and Build Tools 35.0.0. From the repository root, run the [debug checks](../TESTS.md) and then run the same release check as [CI](../.github/workflows/android.yml).

```sh
./gradlew -PtouchGrassUnsigned :app:assembleRelease
scripts/check-release.sh
```

The presence of `-PtouchGrassUnsigned` skips the project's local release signing configuration. R8 and resource shrinking remain enabled. The output is `app/build/outputs/apk/release/app-release-unsigned.apk`. Android requires a signature to install an APK. CI retains test and lint reports and never publishes an APK.

The script checks the packaged app’s identity, launcher, minimum Android version, NFC actions, widget, accessibility service, restart actions, the AndroidX receiver permission on older Android versions, backup rule references and ZIP alignment. It rejects debuggable builds, Internet access, wake lock permission and full package visibility. These checks establish what is packaged. A device test still needs to confirm NFC dispatch, blocking, persistence and recovery.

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
