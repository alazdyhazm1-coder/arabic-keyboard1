# Persistent APK signing and versioning patch — R1

## Baseline inspected
`arabic-keyboard1-main (17).zip`

Archive SHA-256: `4c3d54b2c268c032564a5b38e8dc7bc476f6c53e548be3ab338dd98b775082a0`

## Findings in baseline
- `applicationId` is already stable: `com.arabicsmart.keyboard`.
- `versionCode` is hard-coded to `1` and `versionName` to `0.1.0`.
- No `signingConfigs`, custom signing key, signing properties, or keystore exist in the project archive.
- Workflow builds and uploads `app-debug.apk`; Android's default debug signing is therefore used.
- The workflow currently builds debug and AndroidTest APKs on separate ephemeral GitHub-hosted jobs.

## Changes
1. `app/build.gradle.kts`
   - Reads `APP_VERSION_CODE` and `APP_VERSION_NAME` from CI environment, with local defaults.
   - Configures one persistent JKS signing identity for the debug build when the workflow provides it.
   - Rejects partial signing configuration and a missing keystore file.
2. `.github/workflows/build.yml`
   - Requires three repository secrets: `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`.
   - Materializes the keystore only under `RUNNER_TEMP`, with restrictive permissions.
   - Uses the same signing key for the build job and both instrumentation matrix jobs.
   - Sets a monotonically increasing version code (`100000 + GITHUB_RUN_NUMBER`) and run-based version name.
   - Verifies that the produced APK certificate matches the configured keystore certificate and records its public SHA-256 fingerprint.
   - Retains existing Gradle 9.9.3, JDK 17, Android SDK/Build Tools, JVM/instrumentation tasks, and artifact upload.
3. Adds a local key-generation script, secret setup instructions, and Git ignore patterns for signing material.

## Security and transition
The private keystore is not included in this patch. The user generates it once in a trusted environment and stores it in GitHub repository Actions secrets. The archive contains no private key or password.

Because the previous APK signing certificate is not present in the project source archive, it is impossible to prove from source alone that the new persistent key matches the APK currently installed on the phone. If certificates differ, one one-time uninstall/reinstall is required for the transition. After that, successive CI builds retain the same signing certificate and advance versionCode automatically.

## Validation performed
- Static inspection of the source archive and exact signing/version configuration.
- Patch structure and path review.
- ZIP integrity check performed at packaging time.
- No Gradle build or GitHub Actions run was performed in this environment. CI validation is required after the user creates the keystore and adds the three secrets.
