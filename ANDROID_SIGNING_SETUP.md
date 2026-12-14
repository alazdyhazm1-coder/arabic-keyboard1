# Permanent APK signing — use the already-approved identity

The repository's trusted signed-debug workflow accepts the existing permanent JKS
through GitHub Actions repository secrets. **Do not run**
`tools/create-android-signing-keystore.sh` for this setup: it generates a new
signing identity and cannot reproduce the approved certificate.

The only accepted certificate fingerprint is:

`5284b49d28dd510904cd19c4740c721009a7054d99923e6cbd777c9cc4e5fffb`

The workflow checks the certificate extracted from the supplied keystore before
Gradle runs, then checks the signature on the resulting debug APK again. A
mismatch stops the job and prevents artifact upload.

## Add the three repository Actions secrets

Open the backup repository:

`alazdyhazm1-coder/arabic-keyboard1` → Settings → Secrets and variables → Actions
→ New repository secret.

Add these exact names:

1. `ANDROID_KEYSTORE_BASE64` — the Base64-encoded contents of the **existing approved**
   JKS keystore. Do not generate a replacement key.
2. `ANDROID_KEYSTORE_PASSWORD` — the existing keystore password.
3. `ANDROID_KEY_ALIAS` — the existing alias inside that keystore.

The workflow assumes, as documented by the existing keystore-generation procedure,
that the private-key password is the same as the keystore password. If the existing
approved keystore uses a different key password, stop before running; the current
three-secret interface would need a fourth secret and must not guess or substitute
a password.

Do not send any value in chat, commit it, add it to a repository file, or upload
the JKS. GitHub masks configured secret values in logs; the workflow also avoids
printing them and restores the keystore only under the ephemeral runner temp
directory.

## Trusted workflow behavior

- JVM and API 29/API 30 Instrumentation jobs do not read or require signing secrets.
- The signed-debug job runs only after a manual workflow dispatch targeting
  `phase8_3-b2-4-drafts-session`.
- Ordinary pushes, pull-request events, and other branches cannot enter the signing job.
- The permanent signing identity is attached to the `debug` build type. The dedicated job runs `:app:assembleDebug` with the three secrets; ordinary Debug builds run without them and retain the default debug certificate.
- The package ID remains `com.arabicsmart.keyboard`.
- CI sets `versionCode = 100000 + GITHUB_RUN_NUMBER` and
  `versionName = 0.1.GITHUB_RUN_NUMBER`.
- The workflow verifies the keystore certificate and the final APK certificate
  against the approved fingerprint before uploading
  `arabic-smart-keyboard-signed-apk` as a 30-day Actions artifact.

Open the successful workflow run and download the artifact from its **Artifacts**
section. The dedicated artifact is a Debug-variant APK signed with the approved permanent certificate; it is the intended update package.

## Update compatibility

An in-place Android update requires the same application ID, the same signing
certificate, and a versionCode no lower than the installed application. This
workflow verifies the first two and generates a monotonically increasing version
code. The first signed build is an update only if the currently installed APK
already uses the approved certificate. If it was installed with a different
Debug certificate, Android will reject the update; do not uninstall it until
important local data has been safely preserved and the migration decision is made.
