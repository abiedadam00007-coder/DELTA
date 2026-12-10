#!/usr/bin/env bash
# Rebuilds the guest-side DNS hook (libdelta_dns.so) from source.
#
# The hook is LD_PRELOADed into every PRoot guest process and redirects
# getaddrinfo() to DELTA's in-app DNS forwarder (127.0.0.1:25353). It must
# be a pure-Linux-ABI aarch64 shared object with NO libc dependency
# (symbols resolve from the guest's glibc at load time). Bionic-targeted
# toolchains produce binaries with bionic-isms (e.g. __errno) that break
# glibc consumers — hence the zig/musl build below.
#
# Requirements:
#   - zig 0.13+ for aarch64 (runs inside any aarch64 Linux/glibc env,
#     e.g. `proot-distro login ubuntu`, or a CI ubuntu-arm runner)
#   - or: docker run --rm -v $PWD:/w -w /w arm64v8/ubuntu:24.04 bash scripts/build-dns-hook.sh
#
# Output: linux-runtime/src/main/assets/delta-lib/libdelta_dns.so
set -euo pipefail
cd "$(dirname "$0")/.."

SRC=linux-runtime/src/main/assets/delta-src/dns_hook.c
OUT=linux-runtime/src/main/assets/delta-lib/libdelta_dns.so
ZIG="${ZIG:-zig}"

mkdir -p "$(dirname "$OUT")"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

"$ZIG" cc -target aarch64-linux-musl -O2 -fno-stack-protector -c "$SRC" -o "$TMP/dns_hook.o"
"$ZIG" ld.lld -shared -o "$OUT" "$TMP/dns_hook.o"

# Sanity: no DT_NEEDED entries (libc symbols must stay undefined for the guest).
if command -v readelf >/dev/null && readelf -d "$OUT" | grep -q NEEDED; then
  echo "ERROR: $OUT has DT_NEEDED entries — it must be libc-free" >&2
  exit 1
fi

echo "Built $OUT ($(stat -c%s "$OUT" 2>/dev/null stat -f%z "$OUT" 2>/dev/null || echo ?) bytes)"
sha256sum "$OUT" 2>/dev/null || shasum -a 256 "$OUT"