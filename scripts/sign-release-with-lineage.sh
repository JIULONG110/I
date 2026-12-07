#!/usr/bin/env bash
# Re-sign unsigned Release APKs with the old->new v3 lineage.
set -euo pipefail

apk_dir=${1:-app/build/outputs/apk/release}
apksigner_bin=${APKSIGNER:-"$ANDROID_HOME/build-tools/37.0.0/apksigner"}
for name in ANDROID_KEYSTORE_PATH ANDROID_KEYSTORE_PASSWORD ANDROID_KEY_ALIAS \
            ANDROID_KEY_PASSWORD ANDROID_OLD_KEYSTORE_PATH ANDROID_OLD_KEYSTORE_PASSWORD \
            ANDROID_OLD_KEY_ALIAS ANDROID_OLD_KEY_PASSWORD ANDROID_SIGNING_LINEAGE_PATH; do
  if [ -z "${!name:-}" ]; then
    echo "Missing signing environment: $name" >&2
    exit 2
  fi
done
test -f "$ANDROID_KEYSTORE_PATH" && test -f "$ANDROID_OLD_KEYSTORE_PATH" && \
  test -f "$ANDROID_SIGNING_LINEAGE_PATH" || {
    echo "Signing key or lineage file is missing" >&2
    exit 2
  }

shopt -s nullglob
unsigned_apks=("$apk_dir"/*-release-unsigned.apk)
if [ "${#unsigned_apks[@]}" -eq 0 ]; then
  echo "No unsigned Release APKs found" >&2
  exit 2
fi

for unsigned_apk in "${unsigned_apks[@]}"; do
  signed_apk=${unsigned_apk%-unsigned.apk}.apk
  "$apksigner_bin" sign \
    --lineage "$ANDROID_SIGNING_LINEAGE_PATH" \
    --rotation-min-sdk-version 28 \
    --ks "$ANDROID_OLD_KEYSTORE_PATH" \
    --ks-key-alias "$ANDROID_OLD_KEY_ALIAS" \
    --ks-pass env:ANDROID_OLD_KEYSTORE_PASSWORD \
    --key-pass env:ANDROID_OLD_KEY_PASSWORD \
    --next-signer \
    --ks "$ANDROID_KEYSTORE_PATH" \
    --ks-key-alias "$ANDROID_KEY_ALIAS" \
    --ks-pass env:ANDROID_KEYSTORE_PASSWORD \
    --key-pass env:ANDROID_KEY_PASSWORD \
    --out "$signed_apk" "$unsigned_apk"
  "$apksigner_bin" verify --min-sdk-version 26 --max-sdk-version 27 "$signed_apk" >/dev/null
  "$apksigner_bin" verify --min-sdk-version 28 "$signed_apk" >/dev/null
  rm -- "$unsigned_apk"
  echo "Signed $(basename "$signed_apk") with v3 lineage"
done
