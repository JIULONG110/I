#!/usr/bin/env bash
# Deterministic compatibility check for updates signed with the legacy certificate.
set -euo pipefail

if [ "$#" -lt 2 ] || [ "$#" -gt 3 ]; then
  echo "Usage: $0 previous-release.apk candidate-release.apk [expected-version-name]" >&2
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

previous_package=$("$aapt_bin" dump badging "$previous_apk" | sed -n '/^package:/p' | head -n 1)
candidate_package=$("$aapt_bin" dump badging "$candidate_apk" | sed -n '/^package:/p' | head -n 1)
previous_name=$(sed -n "s/.*name='\([^']*\)'.*/\1/p" <<< "$previous_package")
candidate_name=$(sed -n "s/.*name='\([^']*\)'.*/\1/p" <<< "$candidate_package")
previous_code=$(sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p" <<< "$previous_package")
candidate_code=$(sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p" <<< "$candidate_package")
candidate_version=$(sed -n "s/.*versionName='\([^']*\)'.*/\1/p" <<< "$candidate_package")
if [ "$previous_name" != 'com.iproxy.app' ] || [ "$candidate_name" != "$previous_name" ] ||
   [ -z "$previous_code" ] || [ -z "$candidate_code" ] ||
   [ "$candidate_code" -le "$previous_code" ] ||
   { [ -n "${3:-}" ] && [ "$candidate_version" != "$3" ]; }; then
  echo "Package name or version is not compatible with an in-place update" >&2
  exit 1
fi

previous_cert=$("$apksigner_bin" verify --print-certs "$previous_apk" | sed -n 's/.*SHA-256 digest: //p' | sed -n '1p')
candidate_cert=$("$apksigner_bin" verify --print-certs "$candidate_apk" | sed -n 's/.*SHA-256 digest: //p' | sed -n '1p')
if [ -z "$previous_cert" ] || [ "$previous_cert" != "$candidate_cert" ]; then
  echo "Signing certificate changed; the old app cannot install this update in place" >&2
  exit 1
fi

echo "$previous_name $previous_code -> $candidate_code ($candidate_version): package and signing certificate are compatible"
