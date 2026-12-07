#!/usr/bin/env bash
# Deterministic compatibility check for the one-time v1.0.70 legacy-signed update.
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "Usage: $0 previous-release.apk candidate-release.apk" >&2
  exit 2
fi
previous_apk=$1
candidate_apk=$2
test -f "$previous_apk" && test -f "$candidate_apk" || {
  echo "Previous or candidate APK is missing" >&2
  exit 2
}

aapt_bin=${AAPT:-"$ANDROID_HOME/build-tools/37.0.0/aapt"}
apksigner_bin=${APKSIGNER:-"$ANDROID_HOME/build-tools/37.0.0/apksigner"}
"$apksigner_bin" verify --min-sdk-version 26 "$previous_apk" >/dev/null
"$apksigner_bin" verify --min-sdk-version 26 "$candidate_apk" >/dev/null

previous_package=$("$aapt_bin" dump badging "$previous_apk" | sed -n '/^package:/p')
candidate_package=$("$aapt_bin" dump badging "$candidate_apk" | sed -n '/^package:/p')
if [[ "$previous_package" != *"name='com.iproxy.app' versionCode='169' versionName='1.0.69'"* ]] ||
   [[ "$candidate_package" != *"name='com.iproxy.app' versionCode='170' versionName='1.0.70'"* ]]; then
  echo "Package name or version is not compatible with an in-place update" >&2
  exit 1
fi

previous_cert=$("$apksigner_bin" verify --print-certs "$previous_apk" | sed -n 's/.*SHA-256 digest: //p' | sed -n '1p')
candidate_cert=$("$apksigner_bin" verify --print-certs "$candidate_apk" | sed -n 's/.*SHA-256 digest: //p' | sed -n '1p')
if [ -z "$previous_cert" ] || [ "$previous_cert" != "$candidate_cert" ]; then
  echo "Signing certificate changed; the old app cannot install this update in place" >&2
  exit 1
fi

echo "v1.0.69 -> v1.0.70 package, version, and signing certificate are compatible"
