#!/usr/bin/env bash
# fetch-bundle.sh - re-download the binaries that ship inside the APK (v0.2.0 bundle).
# Reproduces app/src/main/jniLibs/arm64-v8a/* and app/src/main/assets/rootfs/*.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JNI="$ROOT/app/src/main/jniLibs/arm64-v8a"
AST="$ROOT/app/src/main/assets/rootfs"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$JNI" "$AST"

TERMUX=https://packages.termux.dev/apt/termux-main
ALPINE=https://dl-cdn.alpinelinux.org/alpine/v3.20/releases/aarch64

expect_sha() { # file expected
  local got; got="$(sha256sum "$1" | cut -d' ' -f1)"
  if [ "$got" != "$2" ]; then
    echo "SHA-256 mismatch for $1" >&2
    echo "  expected $2" >&2
    echo "  got      $got" >&2
    exit 1
  fi
}

echo "== proot .deb =="
curl -fsSL -o "$WORK/proot.deb" "$TERMUX/pool/main/p/proot/proot_5.1.107.102_aarch64.deb"
expect_sha "$WORK/proot.deb" 10a394b585c2fc2b2c8502544f4e5f1be581dc8bfff79e8ba62f16207423e030

echo "== libtalloc .deb =="
curl -fsSL -o "$WORK/talloc.deb" "$TERMUX/pool/main/libt/libtalloc/libtalloc_2.5.0_aarch64.deb"

echo "== libandroid-shmem .deb =="
curl -fsSL -o "$WORK/shmem.deb" "$TERMUX/pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb"

for d in proot talloc shmem; do
  mkdir -p "$WORK/$d"
  ( cd "$WORK/$d" && ar x "../$d.deb" && for t in data.tar.*; do tar -xf "$t"; done )
done

P="$WORK/proot/data/data/com.termux/files/usr"
cp "$P/bin/proot"                     "$JNI/libproot.so"
cp "$P/libexec/proot/loader"          "$JNI/libproot_loader.so"
cp "$WORK/talloc/data/data/com.termux/files/usr/lib/libtalloc.so.2.5.0" "$JNI/libtalloc.so"
cp "$WORK/shmem/data/data/com.termux/files/usr/lib/libandroid-shmem.so"  "$JNI/libandroid-shmem.so"

echo "== alpine minirootfs =="
curl -fsSL -o "$AST/alpine-minirootfs.bin" "$ALPINE/alpine-minirootfs-3.20.9-aarch64.tar.gz"
expect_sha "$AST/alpine-minirootfs.bin" 7e8b4adbf33b1363b90b50e614bbe7bf3d2c8863f9f1718cbc65a883b27c2f43

chmod 644 "$JNI"/* "$AST"/*
echo
echo "bundle ready:"
ls -l "$JNI" "$AST"
readelf -h "$JNI/libproot.so" | grep -E 'Type|Machine'
