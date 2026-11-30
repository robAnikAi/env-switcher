#!/usr/bin/env bash
# prepare-gsi.sh - explode a Treble GSI system image into a directory rootfs and
# push it to the device. Runs on the LINUX PC, not on the phone.
#
#   ./prepare-gsi.sh /path/to/system.img gsi-aosp13
#
# Input:  a GSI "system.img" from a Treble build (SDK 33 for an Android 13 host).
# Output: /data/local/tmp/envswitcher/<name>/system/... on the device.
#
# No image is downloaded here on purpose: pick the build yourself and verify its
# ro.build.version.sdk == host SDK before using it (the app re-checks it anyway).
set -euo pipefail

IMG="${1:?usage: prepare-gsi.sh <system.img> <name> [serial]}"
NAME="${2:?usage: prepare-gsi.sh <system.img> <name> [serial]}"
SERIAL="${3:-}"
DEST="/data/local/tmp/envswitcher/$NAME"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

ADB=(adb); [ -n "$SERIAL" ] && ADB=(adb -s "$SERIAL")

echo "== 1. identify the image =="
file "$IMG"
# GSI images are sparse ext4 (older) or erofs (Android 12+). Normalise sparse first.
if simg2img "$IMG" "$WORK/system.raw" 2>/dev/null; then
  RAW="$WORK/system.raw"; echo "sparse image -> $RAW"
else
  cp "$IMG" "$WORK/system.raw"; RAW="$WORK/system.raw"; echo "not sparse, using as-is"
fi
file "$RAW"

echo "== 2. extract =="
mkdir -p "$WORK/rootfs/system"
if fsck.erofs --extract="$WORK/rootfs/system" "$RAW" 2>/dev/null; then
  echo "extracted with fsck.erofs"
elif erofsfuse "$RAW" "$WORK/mnt" 2>/dev/null; then
  cp -a "$WORK/mnt/." "$WORK/rootfs/system/"; fusermount -u "$WORK/mnt"; echo "extracted with erofsfuse"
elif debugfs -R "rdump / $WORK/rootfs/system" "$RAW" >/dev/null 2>&1; then
  echo "extracted with debugfs"
else
  echo "FAILED to extract. Install erofs-utils (fsck.erofs) or e2fsprogs (debugfs)." >&2
  exit 1
fi

echo "== 3. verify before it ever reaches the phone =="
BP="$WORK/rootfs/system/build.prop"
[ -f "$BP" ] || { echo "no build.prop in image -> not a system image" >&2; exit 1; }
SDK=$(grep -m1 '^ro.build.version.sdk=' "$BP" | cut -d= -f2)
REL=$(grep -m1 '^ro.build.version.release=' "$BP" | cut -d= -f2)
ABI=$(grep -m1 '^ro.product.cpu.abilist=' "$BP" | cut -d= -f2)
TREBLE=$(grep -m1 '^ro.treble.enabled=' "$BP" | cut -d= -f2)
HOST_SDK=$("${ADB[@]}" shell getprop ro.build.version.sdk | tr -d '\r')
echo "guest SDK=$SDK (Android $REL) treble=$TREBLE abi=$ABI | host SDK=$HOST_SDK"
[ "$SDK" = "$HOST_SDK" ] || echo "WARNING: guest SDK != host SDK; the manager will refuse to launch it (shared /vendor)."
case "$ABI" in *arm64-v8a*) ;; *) echo "FAILED: image has no arm64-v8a" >&2; exit 1 ;; esac

echo "== 4. push (about 1-2 GB, needs ~3 GB free on /data) =="
"${ADB[@]}" shell "mkdir -p $DEST"
tar -C "$WORK/rootfs" -cf - system | "${ADB[@]}" shell "tar -C $DEST -xf -"
"${ADB[@]}" shell "ls -l $DEST/system/build.prop; du -sh $DEST"

cat <<EOF

Done. Now in the app create a profile:
  name        : any
  rootfs      : $DEST
  guestFamily : ANDROID_GSI
  runtime     : LXC_ROOT      (needs root; proot cannot mount binderfs)
  renderer    : HOST_GLES
EOF
