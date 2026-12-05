#!/usr/bin/env bash
set -euo pipefail

# Rebuild the GPLv3 sing-box Android library used by I. Requires Go 1.26,
# JDK 17+, Android SDK platform 24 and Android NDK r28.
repo_root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
build_dir=${SING_BOX_BUILD_DIR:-"$repo_root/.sing-box-build"}
tag=v1.14.7
commit=36c518d82febfc36a2ce65ab5557ab14948e9afa
mkdir -p "$build_dir"
if [[ ! -d "$build_dir/sing-box/.git" ]]; then
  git clone --depth 1 --branch "$tag" https://github.com/SagerNet/sing-box.git "$build_dir/sing-box"
fi
actual=$(git -C "$build_dir/sing-box" rev-parse HEAD)
[[ "$actual" == "$commit" ]] || { echo "Unexpected sing-box source revision: $actual" >&2; exit 1; }

export GOPATH=${GOPATH:-"$build_dir/gopath"}
export PATH="${JAVA_HOME:?Set JAVA_HOME}/bin:$GOPATH/bin:$PATH"
mobile_dir="$build_dir/gomobile-boxgo"
if [[ ! -d "$mobile_dir" ]]; then
  module_dir=$(go mod download -json github.com/sagernet/gomobile@v0.1.12 | python3 -c 'import json,sys; print(json.load(sys.stdin)["Dir"])')
  cp -a "$module_dir" "$mobile_dir"
  chmod -R u+w "$mobile_dir"
fi
python3 "$repo_root/scripts/patch-gomobile-boxgo.py" "$mobile_dir"
export GOMOBILE_BOXGO_SOURCE="$mobile_dir"
(cd "$mobile_dir" && go install ./cmd/gomobile ./cmd/gobind)
gomobile init
# gomobile init refreshes gobind from upstream; restore the namespace-patched binder.
(cd "$mobile_dir" && go install ./cmd/gobind)

tags=with_gvisor,with_quic,with_wireguard,with_utls,with_naive_outbound,with_clash_api,with_usbip,with_openvpn,with_openconnect,badlinkname,tfogo_checklinkname0,with_tailscale,ts_omit_logtail,ts_omit_ssh,ts_omit_drive,ts_omit_taildrop,ts_omit_webclient,ts_omit_doctor,ts_omit_capture,ts_omit_kube,ts_omit_aws,ts_omit_synology,ts_omit_bird
cd "$build_dir/sing-box"
gomobile bind \
  -o "$build_dir/libbox.aar" \
  -target android \
  -androidapi 24 \
  -javapkg=io.nekohasekai \
  -libname=box \
  -ldflags '-X github.com/sagernet/sing-box/constant.Version=1.14.7 -X runtime.godebugDefault=multipathtcp=0,tlssha1=1 -checklinkname=0 -s -w -buildid=' \
  -tags "$tags" \
  ./experimental/libbox
cp "$build_dir/libbox.aar" "$repo_root/app/libs/libbox.aar"
mkdir -p "$repo_root/app/libs/parts"
rm -f "$repo_root/app/libs/parts"/libbox.aar.part-*
split -b 60m -d -a 2 "$repo_root/app/libs/libbox.aar" "$repo_root/app/libs/parts/libbox.aar.part-"
sha256sum "$repo_root/app/libs/libbox.aar"
