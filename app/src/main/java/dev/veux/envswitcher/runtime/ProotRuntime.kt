package dev.veux.envswitcher.runtime

import android.content.Context
import dev.veux.envswitcher.data.EnvironmentProfile
import dev.veux.envswitcher.data.RuntimeKind
import java.io.File

/**
 * Rootless runtime: PRoot + ptrace path translation, no mount(), no namespaces.
 *
 * What it can do: run a Linux arm64 userland inside the app sandbox, with the app's
 * UID and SELinux domain (therefore real Adreno GLES is reachable through the host
 * EGL blobs, only in surfaceless mode).
 *
 * What it cannot do: mount binderfs, create a /vendor view, or start an Android
 * framework. ImageInspector blocks ANDROID_GSI + PROOT_ROOTLESS combinations.
 *
 * The proot binary is NOT bundled (a static arm64 build must be dropped into
 * app/src/main/assets/proot/proot-arm64 — see docs/IMAGE-PREP.md §2). If it is
 * missing the runtime fails with an explicit message instead of pretending.
 */
class ProotRuntime(private val appContext: Context) : EnvironmentRuntime {

    override val kind: RuntimeKind = RuntimeKind.PROOT_ROOTLESS

    override fun start(profile: EnvironmentProfile, ctx: RuntimeContext): RuntimeHandle {
        val proot = installProot()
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
            if (File("/vendor").isDirectory) { add("-b"); add("/vendor") }
            profile.binds.forEach { spec ->
                add("-b"); add(spec)
            }
            add("-w"); add("/")
            add("/bin/sh"); add("-lc"); add(profile.command.ifBlank { "id; uname -a" })
        }

        val pb = ProcessBuilder(argv).directory(File(ctx.rootfsPath))
        pb.redirectErrorStream(true)
        pb.environment().apply {
            put("PROOT_TMP_DIR", ctx.sessionDir.absolutePath)
            // Android kernels restrict seccomp for app processes; proot's own
            // seccomp acceleration has to be switched off.
            put("PROOT_NO_SECCOMP", "1")
            put("HOME", "/root")
            put("TERM", "xterm-256color")
            put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
            put("LD_PRELOAD", "")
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

    private fun installProot(): File {
        val dir = File(appContext.filesDir, "bin").also { it.mkdirs() }
        val target = File(dir, "proot")
        if (!target.isFile || target.length() == 0L) {
            val copied = runCatching {
                appContext.assets.open("proot/proot-arm64").use { input ->
                    target.outputStream().use { out -> input.copyTo(out) }
                }
                true
            }.getOrDefault(false)
            if (!copied) {
                throw RuntimeUnavailable(
                    "Bundled proot binary is missing (assets/proot/proot-arm64). " +
                        "This MVP ships no prebuilt binaries: see docs/IMAGE-PREP.md §2 for the exact " +
                        "proot-distro build command, or use an LXC profile on a rooted device.",
                )
            }
            target.setExecutable(true, false)
        }
        if (!target.canExecute()) throw RuntimeUnavailable("proot at ${target.absolutePath} is not executable")
        return target
    }
}
