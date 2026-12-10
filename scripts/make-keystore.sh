#!/usr/bin/env bash
# Generates the ONE unified DELTA release keystore. Run once, ever.
# The file is written OUTSIDE the repo and must be backed up safely by the owner.
set -euo pipefail

OUT_DIR="${1:-$HOME/delta-signing}"
mkdir -p "$OUT_DIR"
KS="$OUT_DIR/delta-release.jks"

if [ -f "$KS" ]; then
  echo "Keystore already exists at $KS — refusing to overwrite (one key signs all versions)."
  exit 1
fi

read -rsp "Keystore password: " STORE_PW; echo
read -rsp "Key password (leave empty for same): " KEY_PW; echo
KEY_PW="${KEY_PW:-$STORE_PW}"

keytool -genkeypair -v \
  -keystore "$KS" \
  -alias delta-release \
  -keyalg RSA -keysize 4096 -validity 10000 \
  -storepass "$STORE_PW" -keypass "$KEY_PW" \
  -dname "CN=DELTA, OU=Mobile, O=DELTA, L=Unknown, ST=Unknown, C=MA"

chmod 600 "$KS"
echo
echo "Created: $KS"
echo "BACK IT UP NOW (offline copy). This single key signs every DELTA version."
echo "For local builds create keystore.properties in the repo root (git-ignored):"
cat <<EOF
storeFile=$KS
storePassword=<password>
keyAlias=delta-release
keyPassword=<password>
EOF