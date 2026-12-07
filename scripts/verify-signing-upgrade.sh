#!/usr/bin/env bash
# Run only on an isolated test emulator/device. Installs the previous APK first.
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "Usage: $0 previous-release.apk candidate-release.apk" >&2
  exit 2
fi
previous_apk=$1
candidate_apk=$2
test -f "$previous_apk" && test -f "$candidate_apk" || {
  echo "Both APK paths must exist" >&2
  exit 2
}

adb_bin=${ADB:-adb}
connected=$("$adb_bin" devices | awk 'NR > 1 && $2 == "device" { count++ } END { print count + 0 }')
if [ "$connected" -ne 1 ]; then
  echo "Connect exactly one isolated test device (found $connected)" >&2
  exit 2
fi
api=$("$adb_bin" shell getprop ro.build.version.sdk | tr -d '\r')
if [ "$api" -lt 28 ]; then
  echo "API $api uses the legacy signer; in-place upgrade can work, but this old certificate is not secure" >&2
fi

"$adb_bin" install -r "$previous_apk"
"$adb_bin" install -r "$candidate_apk"
"$adb_bin" shell pm path com.iproxy.app
echo "In-place installation succeeded on API $api. Check saved nodes, VPN connection and in-app updates manually."
