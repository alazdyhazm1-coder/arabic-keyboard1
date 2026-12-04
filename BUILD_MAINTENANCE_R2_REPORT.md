# Build Maintenance R2 — Report

## Purpose
Correct the Gradle selection in GitHub Actions, use the current security-patched Gradle release, and publish the APK as a directly downloadable raw `.apk` artifact.

## Baseline
- Full source archive: `arabic-keyboard1-main (13).zip`
- Baseline ZIP SHA-256: `72e9d7b30be1d5c332a28ca27379079ada0e5cdd8d2c26efd4aa22dbb80528b6`
- R1 patch layered on top: `build-maintenance-gradle-artifact-r1.zip`

## Exact build-tool versions in this candidate
- Gradle: `9.9.3`
- Android Gradle Plugin: `9.4.1`
- Kotlin Gradle Plugin: `2.5.0`
- JDK: `17` (unchanged)
- compileSdk / targetSdk / minSdk: `35 / 35 / 29` (unchanged)
- Android SDK Build Tools: `36.0.0`

## Changes in R2
1. `build.gradle.kts`: retained the R1 AGP 9.4.1 + KGP 2.5.0 built-in-Kotlin migration.
2. `app/build.gradle.kts`: retained the R1 built-in Kotlin compiler configuration and JVM 17 target.
3. `.github/workflows/build.yml`:
   - selects Gradle `9.9.3` explicitly using `gradle/actions/setup-gradle@v6`;
   - prints the active Gradle executable path and version;
   - fails immediately unless the active version is exactly `9.9.3` (prevents silent fallback to 8.9);
   - preserves Android SDK 35 and Build Tools 36.0.0 installation;
   - preserves the test/build command and APK existence/size/SHA-256 checks;
   - uploads the single APK as a raw file (`archive: false`), so it is not wrapped in an artifact ZIP;
   - writes the artifact URL, ID, and artifact digest into the GitHub Step Summary.

## Compatibility note
Kotlin 2.5.0's published fully-supported Gradle range ends at 9.8.1. Kotlin's documentation permits using newer Gradle releases up to the latest, while warning that deprecation messages may appear and some new Gradle features may not work. Gradle 9.9.3 is selected to include the security fixes in Gradle 9.9.2 and the follow-up 9.9.3 patch. This exact combination must therefore be confirmed by the project's GitHub Actions build; it is not claimed as locally tested.

AGP 9.4 requires Gradle 9.6.0 or later, Build Tools 36.0.0, and JDK 17. Gradle 9.9.3 satisfies the AGP minimum.

## Validation status
- Baseline ZIP integrity: passed.
- R1 ZIP integrity: passed.
- Static file overlay: passed.
- Exact Gradle-version guard in workflow: present.
- Direct APK artifact upload configuration: present.
- Gradle build, unit tests, APK production, and GitHub Actions: **not run in this environment** (no Gradle executable, Android SDK, or project repository credentials).

## Required CI acceptance
Run from the repository after applying this candidate:

```bash
gradle --version
gradle --no-daemon :app:testDebugUnitTest :app:assembleDebug
```

The workflow must show `Gradle 9.9.3`, successful unit tests and `assembleDebug`, a non-empty `app-debug.apk`, and a downloadable raw Artifact named `app-debug.apk`. If the version guard fails, inspect the workflow file in the exact commit used by the run; do not proceed with Gradle 8.9.

## Files changed
- `build.gradle.kts`
- `app/build.gradle.kts`
- `.github/workflows/build.yml`

No application source files were modified.
