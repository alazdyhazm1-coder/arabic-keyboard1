# Persistent APK updates — initial setup

This project currently builds `debug` APKs without an explicit signing config and
keeps `versionCode = 1`. A debug APK's default certificate is not a project-owned,
versioned signing identity. The patch makes CI sign every debug APK with one
persistent JKS supplied through GitHub Actions secrets, and assigns a higher
versionCode to each new workflow run.

## 1. Create the permanent keystore once

Run `tools/create-android-signing-keystore.sh` in a trusted environment with a
JDK (`keytool`) and Bash. The default output is outside the repository:

`$HOME/arabic-smart-keyboard-signing/`

Use a strong password. When `keytool` asks for the private-key password, press
Enter to reuse the keystore password. The script creates:

- `arabic-smart-keyboard.jks` — the private signing keystore.
- `arabic-smart-keyboard.jks.base64.txt` — its Base64 representation for a GitHub secret.

Do not commit or upload the JKS file to the repository. Keep at least two secure
offline backups. The private key cannot be reconstructed from an APK certificate.

## 2. Add repository Actions secrets

In GitHub, open the repository → Settings → Secrets and variables → Actions →
New repository secret. Add exactly these three repository secrets:

1. `ANDROID_KEYSTORE_BASE64` — the entire one-line content of the `.base64.txt` file.
2. `ANDROID_KEYSTORE_PASSWORD` — the keystore password.
3. `ANDROID_KEY_ALIAS` — `arabic-smart-keyboard` (or the alias selected when generating it).

The workflow fails before building if any secret is absent or the keystore cannot
be opened. Secret values are never printed. The APK certificate fingerprint is
public and is printed so successive runs can be compared.

## 3. Apply the source patch

Apply the files in this patch at their repository-relative paths. The only
existing files changed are:

- `app/build.gradle.kts`
- `.github/workflows/build.yml`

New files:

- `tools/create-android-signing-keystore.sh`
- `.gitignore`
- `ANDROID_SIGNING_SETUP.md`

The workflow keeps Gradle 9.9.3, JDK 17, Android SDK 35, Build Tools 36.0.0,
the existing JVM tests, the API 29/30 instrumentation matrix, and the APK
artifact upload.

## 4. Version increments

For every new workflow run, the workflow sets:

- `versionCode = 100000 + GITHUB_RUN_NUMBER`
- `versionName = 0.1.GITHUB_RUN_NUMBER`

A rerun of the same workflow run keeps the same version code. A new run gets a
larger one. Local builds without CI environment variables use versionCode 100000
and the local default debug signature; they are not the canonical update APKs.

## 5. One-time transition warning

Android permits an in-place update only when the package ID and signing
certificate match and the new version code is not lower than the installed one.
This project keeps `applicationId = com.arabicsmart.keyboard` and increases
versionCode automatically.

The new persistent keystore is a new signing identity. If the APK currently on
the phone was signed with a different debug certificate, Android will reject
the first APK signed with this keystore. In that case a one-time uninstall is
required to move to the permanent signing identity; preserve/export clipboard
data first if it matters. After installing the first APK signed with the new
keystore, every subsequent CI APK uses the same certificate and can be installed
as an update without uninstalling.

Do not create a second keystore later. Losing this keystore means losing the
ability to sign compatible updates with this identity.
