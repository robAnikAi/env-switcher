package dev.veux.envswitcher.runtime

import android.content.Context
import dev.veux.envswitcher.core.Paths
import dev.veux.envswitcher.core.RootShell
import dev.veux.envswitcher.data.EnvironmentProfile
import dev.veux.envswitcher.data.RuntimeKind
import java.io.File

/**
 * Root runtime: namespaces + bind mounts through a small root shell script.
 *
 * The app never performs privileged syscalls itself. It stages guest-init.sh and
 * calls it via `su -c`, so every privileged action is auditable in one file and
 * the manager can be uninstalled without leaving mounts behind (stop is also run
 * on service destruction).
 */
class LxcRuntime(private val appContext: Context) : EnvironmentRuntime {

    override val kind: RuntimeKind = RuntimeKind.LXC_ROOT

    override fun start(profile: EnvironmentProfile, ctx: RuntimeContext): RuntimeHandle {
        val su = RootShell.findSu()
            ?: throw RuntimeUnavailable("no su binary: LXC runtime requires root (Magisk/KernelSU)")
        val init = Paths.stagedScript(appContext, "guest-init.sh")

        val cmdline = buildString {
            append("sh ").append(Paths.shellQuote(init.absolutePath))
            append(" start ")
            append(Paths.shellQuote(ctx.rootfsPath)).append(' ')
            append(profile.width).append(' ').append(profile.height).append(' ').append(profile.dpi).append(' ')
            append(Paths.shellQuote(ctx.sessionDir.absolutePath)).append(' ')
            append(Paths.shellQuote(ctx.logFile.absolutePath))
            val cmd = profile.command.ifBlank { "/system/bin/sh" }
            append(' ').append(Paths.shellQuote(cmd))
            profile.binds.forEach { spec ->
                append(' ').append(Paths.shellQuote("bind:$spec"))
            }
        }

        ctx.onLog("[lxc] su -c $cmdline")
        val pb = ProcessBuilder(su, "-c", cmdline)
        pb.redirectErrorStream(true)
        val process = pb.start()
        return RuntimeHandle(process, "lxc")
    }

    override fun stop(profile: EnvironmentProfile, handle: RuntimeHandle?) {
        handle?.process?.let { p ->
            if (p.isAlive) {
                // SIGTERM the su wrapper; the guest's own trap then unmounts.
                p.destroy()
                runCatching { p.waitFor() }
            }
        }
        // Belt and braces: run the idempotent stop path even if the wrapper was killed hard.
        runCatching {
            val init = File(appContext.filesDir, "scripts/guest-init.sh")
            if (init.isFile) {
                RootShell.runRoot(
                    "sh ${Paths.shellQuote(init.absolutePath)} stop ${Paths.shellQuote(profile.rootfsPath)}",
                    30,
                )
            }
        }
    }
}
