#!/usr/bin/env bash
# probe-host.sh - what the host actually allows. Run over adb, not in the app.
#   ./probe-host.sh            # device via adb
#   ./probe-host.sh serial     # specific device
set -uo pipefail
ADB=(adb)
[ $# -ge 1 ] && ADB=(adb -s "$1")

sh_dev() { "${ADB[@]}" shell "$@" 2>&1; }

echo "=== build / hardware ==="
sh_dev 'getprop ro.product.device; getprop ro.product.model; getprop ro.build.version.release; getprop ro.build.version.sdk; getprop ro.board.platform; getprop ro.soc.model; getprop ro.boot.hardware'
sh_dev 'uname -a'

echo "=== virtualization (expect: no KVM) ==="
sh_dev 'ls -l /dev/kvm 2>&1; getprop ro.kernel.qemu; ls /dev/binderfs 2>&1 | head; ls -l /dev/binder /dev/hwbinder /dev/vndbinder 2>&1'

echo "=== root / SELinux ==="
sh_dev 'which su 2>&1; getenforce 2>&1; getprop ro.debuggable; getprop ro.secure'
sh_dev 'getprop ro.miui.ui.version.name; getprop ro.miui.ui.version.code; getprop ro.config.low_ram; getprop persist.sys.miui_optimization'

echo "=== graphics stack (this is the guest compatibility boundary) ==="
sh_dev 'ls -l /vendor/lib64/libEGL_adreno.so /vendor/lib64/libGLESv2_adreno.so /vendor/lib64/libvulkan_qti* 2>&1'
sh_dev 'getprop | grep -Ei "gles|egl|vulkan|gralloc" | head -20'
echo "--- AIDL graphics services present on the host (guest must speak the same ones) ---"
sh_dev 'service list 2>/dev/null | grep -Ei "allocator|mapper|composer|graphics" '
echo "--- kernel support the container needs ---"
sh_dev 'grep -E "binder|ashmem|memfd|erofs|overlay" /proc/filesystems 2>&1; ls /sys/module/binder 2>&1'
sh_dev 'zcat /proc/config.gz 2>/dev/null | grep -E "CONFIG_ANDROID_BINDERFS|CONFIG_EROFS_FS|CONFIG_OVERLAY_FS|CONFIG_KVM" || echo "config.gz not readable (typical on production builds)"'

echo "=== memory (8 GB class device, MIUI baseline) ==="
sh_dev 'head -5 /proc/meminfo; cat /proc/swaps; getprop ro.lmk.critical_upgrade; dumpsys meminfo 2>/dev/null | tail -5'

echo "=== writable staging area for images ==="
sh_dev 'ls -ld /data/local/tmp; df -h /data | tail -1'
