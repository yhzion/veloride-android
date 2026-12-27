#!/usr/bin/env bash
# Builds libtailnet.so, the app's Tailscale node, for one Android ABI.
#
#   native/tailscale/build.sh <abi> <out-dir>      abi: arm64-v8a | armeabi-v7a
#
# Run by the Gradle tasks tailnet_<abi>. go.mod and go.sum pin every module and the Go
# toolchain, which GOTOOLCHAIN=auto fetches when the installed Go is older.
# Android NDK: ANDROID_NDK_HOME, else the newest under ANDROID_HOME/ndk.
set -euo pipefail

abi=${1:?abi}
out=${2:?out dir}
cd "$(dirname "$0")"

case $abi in
arm64-v8a) goarch=arm64 clang=aarch64-linux-android33-clang ;;
armeabi-v7a) goarch=arm clang=armv7a-linux-androideabi33-clang ;;
*) echo "unsupported ABI $abi" >&2; exit 2 ;;
esac

ndk=${ANDROID_NDK_HOME:-}
if [[ -z $ndk ]]; then
	sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
	ndk=$(ls -d "$sdk"/ndk/*/ 2>/dev/null | sort -V | tail -1)
fi
cc=$(ls "${ndk%/}"/toolchains/llvm/prebuilt/*/bin/"$clang" 2>/dev/null | head -1)
[[ -n $cc ]] || { echo "Android NDK clang not found under ${ndk:-ANDROID_HOME/ndk}" >&2; exit 1; }

# Features of tailscaled that an app's node never uses.
omit=ts_omit_ssh,ts_omit_webclient,ts_omit_taildrop,ts_omit_drive,ts_omit_aws,ts_omit_gro,ts_omit_appconnectors,ts_omit_ktail,ts_omit_clientupdate,ts_omit_completion,ts_omit_completion_scripts,ts_omit_doctor,ts_omit_capture,ts_omit_cliconndiag,ts_omit_colorable,ts_omit_cloud,ts_omit_kube,ts_omit_bird,ts_omit_iptables,ts_omit_dbus,ts_omit_desktop_sessions,ts_omit_favorites,ts_omit_flashappliance,ts_omit_hujsonconf,ts_omit_debugeventbus,ts_omit_debugportmapper,ts_omit_androidbin

mkdir -p "$out"
GOTOOLCHAIN=auto GOFLAGS=-mod=readonly CGO_ENABLED=1 GOOS=android GOARCH=$goarch GOARM=7 CC=$cc \
	go build -buildmode=c-shared -trimpath -buildvcs=false -tags="$omit" \
	-ldflags='-s -w -extldflags=-Wl,-soname,libtailnet.so' -o "$out/libtailnet.so" .
rm -f "$out/libtailnet.h"
