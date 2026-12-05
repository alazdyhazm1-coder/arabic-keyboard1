#!/usr/bin/env bash
set -euo pipefail

if ! command -v keytool >/dev/null 2>&1; then
  echo "ERROR: keytool was not found. Install a JDK first." >&2
  exit 1
fi

OUT_DIR="${1:-$HOME/arabic-smart-keyboard-signing}"
ALIAS="${2:-arabic-smart-keyboard}"
KEYSTORE="$OUT_DIR/arabic-smart-keyboard.jks"
BASE64_FILE="$OUT_DIR/arabic-smart-keyboard.jks.base64.txt"

mkdir -p "$OUT_DIR"
chmod 700 "$OUT_DIR"
if [[ -e "$KEYSTORE" || -e "$BASE64_FILE" ]]; then
  echo "ERROR: Signing files already exist in: $OUT_DIR" >&2
  echo "Refusing to overwrite an existing signing identity." >&2
  exit 1
fi

umask 077
cat <<'MSG'
You are creating the permanent signing identity for Arabic Smart Keyboard.
Choose a strong password and keep it in a password manager.
When keytool asks for the key password, press ENTER to use the SAME password
as the keystore password. The GitHub workflow is configured for this choice.
Do not upload the .jks file to the repository or send it in chat.
MSG

keytool -genkeypair -v \
  -keystore "$KEYSTORE" \
  -storetype JKS \
  -alias "$ALIAS" \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000 \
  -sigalg SHA256withRSA \
  -dname "CN=Arabic Smart Keyboard, OU=APK Signing, O=Personal"

chmod 600 "$KEYSTORE"
base64 "$KEYSTORE" | tr -d '\r\n' > "$BASE64_FILE"
chmod 600 "$BASE64_FILE"

printf '\nKeystore created: %s\n' "$KEYSTORE"
printf 'Alias: %s\n' "$ALIAS"
printf 'Base64 secret file: %s\n\n' "$BASE64_FILE"
echo "Certificate fingerprint (public; safe to record):"
keytool -list -v -keystore "$KEYSTORE" -alias "$ALIAS"
cat <<MSG

Next, create these GitHub repository Actions secrets:
  ANDROID_KEYSTORE_BASE64   = entire content of $BASE64_FILE
  ANDROID_KEYSTORE_PASSWORD = the keystore password you entered
  ANDROID_KEY_ALIAS         = $ALIAS

Keep the JKS file in at least two secure offline backups. Do not commit either
file to Git. After the Base64 secret is saved in GitHub, remove the .base64.txt
copy from ordinary Downloads/temporary folders; retain the protected JKS backup.
MSG
