# Third-party components bundled in the APK

Starting with v0.2.0 the APK contains a ready-to-run rootless environment. Exact provenance of
every bundled file, so the build is auditable and the licences are traceable.

## 1. proot — `libproot.so`, `libproot_loader.so`

- Package: `proot` version `5.1.107.102`, architecture `aarch64` (Termux build).
- Source of the binaries: Termux main repository,
  `https://packages.termux.dev/apt/termux-main/pool/main/p/proot/proot_5.1.107.102_aarch64.deb`
  (SHA-256 of the .deb: `10a394b585c2fc2b2c8502544f4e5f1be581dc8bfff79e8ba62f16207423e030`).
- Files taken: `data/data/com.termux/files/usr/bin/proot` → `libproot.so`,
  `data/data/com.termux/files/usr/libexec/proot/loader` → `libproot_loader.so`.
- Upstream: https://github.com/termux/proot (fork of https://proot-me.github.io/).
- Licence: **GPL-2.0**. The APK redistributes a GPL-2.0 binary, therefore the corresponding source
  must be available: it is published upstream (link above) and the exact .deb used is pinned by the
  hash in this file. If you redistribute this APK further, keep this notice and the source pointer.

## 2. talloc — `libtalloc.so` (installed at runtime as `libtalloc.so.2`)

- Package: `libtalloc` `2.5.0` aarch64, from Termux main:
  `https://packages.termux.dev/apt/termux-main/pool/main/libt/libtalloc/libtalloc_2.5.0_aarch64.deb`.
- File taken: `usr/lib/libtalloc.so.2.5.0` (SONAME `libtalloc.so.2`) → `libtalloc.so`.
- Upstream: https://talloc.samba.org/
- Licence: **LGPL-3.0-or-later** (as declared by the talloc project).
- Note: AGP packages only `*.so` names, so the file ships as `libtalloc.so` and
  `ProotRuntime` copies it to `files/libexec/libtalloc.so.2` before launch to satisfy proot's
  `DT_NEEDED`.

## 3. libandroid-shmem — `libandroid-shmem.so`

- Package: `libandroid-shmem` `0.7` aarch64, from Termux main:
  `https://packages.termux.dev/apt/termux-main/pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb`.
- Upstream: https://github.com/termux/libandroid-shmem
- Licence: see the upstream repository (per-package licence file was not included in the .deb;
  verify before redistribution).

## 4. Alpine Linux minirootfs — `assets/rootfs/alpine-minirootfs.bin`

- File: `alpine-minirootfs-3.20.9-aarch64.tar.gz`,
  `https://dl-cdn.alpinelinux.org/alpine/v3.20/releases/aarch64/alpine-minirootfs-3.20.9-aarch64.tar.gz`
- SHA-256 of the upstream archive:
  `7e8b4adbf33b1363b90b50e614bbe7bf3d2c8863f9f1718cbc65a883b27c2f43`
- Renamed to `.bin` because aapt2 decompresses `.tar.gz` assets and drops the extension; the file
  inside the APK is byte-identical to the upstream gzip (verified by magic `1f 8b`).
- Licence: the minirootfs is a collection of packages under their own licences (musl MIT,
  BusyBox GPL-2.0, apk-tools GPL-2.0, and others). Package-level licences:
  https://git.alpinelinux.org/aports/tree/main/<package>/APKBUILD

## Reproducing the bundle

```bash
bash scripts/fetch-bundle.sh   # downloads exactly the artifacts above and verifies their hashes
```

Nothing else third-party is bundled. The Android app code itself depends only on AndroidX,
Jetpack Compose and kotlinx-coroutines (Apache-2.0).
