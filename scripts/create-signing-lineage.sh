#!/usr/bin/env bash
# Run offline with the old and new private keys; keep the output out of Git.
set -euo pipefail

apksigner_bin=${APKSIGNER:-"$ANDROID_HOME/build-tools/37.0.0/apksigner"}
for name in ANDROID_KEYSTORE_PATH ANDROID_KEYSTORE_PASSWORD ANDROID_KEY_ALIAS \
            ANDROID_KEY_PASSWORD ANDROID_OLD_KEYSTORE_PATH ANDROID_OLD_KEYSTORE_PASSWORD \
            ANDROID_OLD_KEY_ALIAS ANDROID_OLD_KEY_PASSWORD ANDROID_SIGNING_LINEAGE_PATH; do
  if [ -z "${!name:-}" ]; then
    echo "Missing signing environment: $name" >&2
    exit 2
  fi
done
if [ -e "$ANDROID_SIGNING_LINEAGE_PATH" ]; then
  echo "Refusing to overwrite an existing lineage" >&2
  exit 2
fi

umask 077
"$apksigner_bin" rotate \
  --out "$ANDROID_SIGNING_LINEAGE_PATH" \
  --old-signer \
  --ks "$ANDROID_OLD_KEYSTORE_PATH" \
  --ks-key-alias "$ANDROID_OLD_KEY_ALIAS" \
  --ks-pass env:ANDROID_OLD_KEYSTORE_PASSWORD \
  --key-pass env:ANDROID_OLD_KEY_PASSWORD \
  --new-signer \
  --ks "$ANDROID_KEYSTORE_PATH" \
  --ks-key-alias "$ANDROID_KEY_ALIAS" \
  --ks-pass env:ANDROID_KEYSTORE_PASSWORD \
  --key-pass env:ANDROID_KEY_PASSWORD
echo "Created signing lineage at $ANDROID_SIGNING_LINEAGE_PATH; store it offline and configure its base64 as a CI Secret."
