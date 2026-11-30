package dev.veux.envswitcher.runtime

import android.content.Context
import dev.veux.envswitcher.data.EnvironmentProfile
import dev.veux.envswitcher.data.RuntimeKind
import java.io.File

/**
 * Rootless runtime: PRoot + ptrace path translation, no mount(), no namespaces.
 *
 * The proot machinery ships inside the APK as native libraries, because on API 29+ a
 * `untrusted_app` may only execute files from `nativeLibraryDir` (exec from `filesDir`
 * is denied). Layout:
 *
 *   libproot.so          proot itself (PT_INTERP=/system/bin/linker64, bionic)
 *   libproot_loader.so   proot's tracee-side loader (PROOT_LOADER)
 *   libtalloc.so.2       NEEDED by proot (exact SONAME matters)
 *   libandroid-shmem.so  NEEDED by proot (SysV shm emulation, --sysvipc)
 *
 * What it can do: run a Linux arm64 userland (musl or glibc) inside the app sandbox with
 * the app's UID and SELinux domain. What it cannot do: mount binderfs, provide a /vendor
 * view, or start an Android framework - that is why ImageInspector refuses
 * ANDROID_GSI + PROOT_ROOTLESS.
 */
class ProotRuntime(private val appContext: Context) : EnvironmentRuntime {

    override val kind: RuntimeKind = RuntimeKind.PROOT_ROOTLESS

    override fun start(profile: EnvironmentProfile, ctx: RuntimeContext): RuntimeHandle {
        val nativeDir = File(appContext.applicationInfo.nativeLibraryDir)
        val proot = File(nativeDir, "libproot.so")
        val loader = File(nativeDir, "libproot_loader.so")
        val talloc = File(nativeDir, "libtalloc.so")
        val shmem = File(nativeDir, "libandroid-shmem.so")

        listOf(proot, loader, talloc, shmem).firstOrNull { !it.isFile }?.let { missing ->
            throw RuntimeUnavailable(
                "Bundled proot runtime is incomplete: ${missing.name} not found in " +
                    "${nativeDir.absolutePath}. Reinstall the APK (native libs are unpacked at install time).",
            )
        }
        if (!proot.canExecute()) {
            throw RuntimeUnavailable("proot at ${proot.absolutePath} is not executable")
        }
        if (!File(ctx.rootfsPath, "bin/busybox").isFile && !File(ctx.rootfsPath, "bin/sh").exists()) {
            throw RuntimeUnavailable("rootfs ${ctx.rootfsPath} has no shell; provision an environment first")
        }

        // AGP only packages files named *.so, but proot records DT_NEEDED "libtalloc.so.2"
        // (SONAME). Materialise that exact name in the app sandbox and put it on the
        // library path. A copy is used rather than LD_PRELOAD so nothing is forced into
        // the guest's musl loader.
        val libDir = File(appContext.filesDir, "libexec").also { it.mkdirs() }
        val tallocSo2 = File(libDir, "libtalloc.so.2")
        if (!tallocSo2.isFile || tallocSo2.length() != talloc.length()) {
            talloc.inputStream().use { input -> tallocSo2.outputStream().use { input.copyTo(it) } }
            tallocSo2.setReadable(true, true)
        }

        val argv = buildList {
            add(proot.absolutePath)
            add("--link2symlink")
            add("--kill-on-exit")
            add("--sysvipc")
            add("-0")
            add("-r"); add(ctx.rootfsPath)
            add("-b"); add("/dev")
            add("-b"); add("/proc")
            add("-b"); add("/sys")
            add("-w"); add("/")
            profile.binds.forEach { spec ->
                add("-b"); add(spec)
            }
            // Empty command = interactive shell kept alive on the guest's stdin.
            add("/bin/sh")
            if (profile.command.isBlank()) {
                add("-i")
            } else {
                add("-lc"); add(profile.command)
            }
        }

        val pb = ProcessBuilder(argv).directory(File(ctx.rootfsPath))
        pb.redirectErrorStream(true)
        pb.environment().apply {
            put("LD_LIBRARY_PATH", "${nativeDir.absolutePath}:${libDir.absolutePath}")
            put("PROOT_LOADER", loader.absolutePath)
            put("PROOT_TMP_DIR", ctx.sessionDir.absolutePath)
            // Android constrains seccomp for app processes; proot's own seccomp
            // acceleration has to be disabled or it fails with EPERM inside the tracee.
            put("PROOT_NO_SECCOMP", "1")
            put("HOME", "/root")
            put("TERM", "xterm-256color")
            put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
        }
        ctx.onLog("[proot] ${argv.joinToString(" ")}")
        return RuntimeHandle(pb.start(), "proot")
    }

    override fun stop(profile: EnvironmentProfile, handle: RuntimeHandle?) {
        handle?.process?.let { p ->
            if (p.isAlive) {
                p.destroy()
                runCatching { p.waitFor() }
                if (p.isAlive) p.destroyForcibly()
            }
        }
    }
}
