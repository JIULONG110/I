#!/usr/bin/env bash
# One-time v1.0.70 compatibility release using the publicly exposed v1.0.69 key.
set -euo pipefail

apk_dir=${1:-app/build/outputs/apk/release}
apksigner_bin=${APKSIGNER:-"$ANDROID_HOME/build-tools/37.0.0/apksigner"}
for name in ANDROID_KEYSTORE_PATH ANDROID_KEYSTORE_PASSWORD ANDROID_KEY_ALIAS ANDROID_KEY_PASSWORD; do
  if [ -z "${!name:-}" ]; then
    echo "Missing legacy signing environment: $name" >&2
    exit 2
  fi
done
if [ ! -f "$ANDROID_KEYSTORE_PATH" ]; then
  echo "Legacy keystore is missing" >&2
  exit 2
fi

shopt -s nullglob
unsigned_apks=("$apk_dir"/*-release-unsigned.apk)
if [ "${#unsigned_apks[@]}" -ne 5 ]; then
  echo "Expected five unsigned Release APKs, found ${#unsigned_apks[@]}" >&2
  exit 2
fi

for unsigned_apk in "${unsigned_apks[@]}"; do
  signed_apk=${unsigned_apk%-unsigned.apk}.apk
  "$apksigner_bin" sign \
    --ks "$ANDROID_KEYSTORE_PATH" \
    --ks-key-alias "$ANDROID_KEY_ALIAS" \
    --ks-pass env:ANDROID_KEYSTORE_PASSWORD \
    --key-pass env:ANDROID_KEY_PASSWORD \
    --out "$signed_apk" "$unsigned_apk"
  "$apksigner_bin" verify --min-sdk-version 26 "$signed_apk" >/dev/null
  rm -- "$unsigned_apk"
  echo "Signed $(basename "$signed_apk") with the v1.0.69 certificate"
done
