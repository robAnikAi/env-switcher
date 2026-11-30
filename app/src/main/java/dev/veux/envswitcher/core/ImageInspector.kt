package dev.veux.envswitcher.core

import dev.veux.envswitcher.data.EnvironmentProfile
import dev.veux.envswitcher.data.GuestFamily
import dev.veux.envswitcher.data.Renderer
import dev.veux.envswitcher.data.RuntimeKind
import java.io.File

enum class Level { OK, WARN, BLOCKER }

data class Check(val level: Level, val code: String, val message: String)

data class InspectionReport(val checks: List<Check>) {
    val blockers: List<Check> get() = checks.filter { it.level == Level.BLOCKER }
    val warnings: List<Check> get() = checks.filter { it.level == Level.WARN }
    val canLaunch: Boolean get() = blockers.isEmpty()

    fun headline(): String = when {
        blockers.isNotEmpty() -> "${blockers.size} blocker(s): ${blockers.first().message}"
        warnings.isNotEmpty() -> "launchable, ${warnings.size} warning(s)"
        else -> "launchable"
    }
}

/**
 * Encodes the real compatibility rules between a guest rootfs and this host.
 *
 * These are not cosmetic checks: each BLOCKER corresponds to a hard ABI/kernel
 * boundary described in docs/ARCHITECTURE.md. The manager refuses to launch an
 * image that would only fail later with an opaque binder/gralloc error.
 */
object ImageInspector {

    /**
     * @param resolvePath required on purpose: profiles store `${FILES}`-style placeholders, and
     *   inspecting the raw string made perfectly provisioned rootfs directories look missing.
     *   Making the resolver mandatory means no call site can forget it.
     */
    fun inspect(
        profile: EnvironmentProfile,
        host: HostFacts,
        resolvePath: (String) -> String,
    ): InspectionReport {
        val resolvedPath = resolvePath(profile.rootfsPath)
        val rootfs = File(resolvedPath)
        val checks = mutableListOf<Check>()

        // ---- host capability context (informational, applies to every profile) ----
        checks += if (host.kvmPresent) {
            Check(Level.OK, "host.kvm", "/dev/kvm present (unexpected on SM6375/5.4)")
        } else {
            Check(
                Level.WARN, "host.no_kvm",
                "No /dev/kvm: hardware virtualization (AVF/QEMU/Waydroid-QEMU) is unavailable. " +
                    "Only same-kernel containers or user-space emulation can run a guest.",
            )
        }
        if (host.selinuxEnforcing && profile.runtime == RuntimeKind.LXC_ROOT) {
            checks += Check(
                Level.WARN, "host.selinux",
                "SELinux is enforcing: the guest needs its own domain (sepolicy patch) or it will be " +
                    "confined to untrusted_app and cannot mount binderfs.",
            )
        }

        // ---- path ----
        if (resolvedPath.isBlank() || !rootfs.isDirectory) {
            checks += Check(Level.BLOCKER, "rootfs.missing", "rootfs directory does not exist: $resolvedPath")
            return InspectionReport(checks)
        }
        if (!rootfs.canRead()) {
            checks += Check(Level.BLOCKER, "rootfs.unreadable", "rootfs is not readable by this app: $resolvedPath")
        }

        // ---- runtime vs. privilege ----
        when (profile.runtime) {
            RuntimeKind.LXC_ROOT -> {
                checks += if (host.isRooted) {
                    Check(Level.OK, "root.present", "su found at ${host.suPath}")
                } else {
                    Check(
                        Level.BLOCKER, "root.missing",
                        "LXC runtime needs CAP_SYS_ADMIN (mount binderfs/proc/tmpfs, setns). No su binary on this device.",
                    )
                }
            }
            RuntimeKind.PROOT_ROOTLESS -> {
                if (profile.guestFamily == GuestFamily.ANDROID_GSI) {
                    checks += Check(
                        Level.BLOCKER, "runtime.proot_android",
                        "An Android guest cannot run under proot: the framework needs its own binderfs mount " +
                            "and mount namespaces, which proot cannot provide. Use LXC_ROOT with root.",
                    )
                }
            }
        }

        checks += when (profile.guestFamily) {
            GuestFamily.ANDROID_GSI -> inspectAndroid(rootfs, profile, host)
            GuestFamily.LINUX_ROOTFS -> inspectLinux(rootfs, profile)
        }

        // ---- resources ----
        if (host.totalRamMb in 1..6143) {
            checks += Check(Level.WARN, "host.ram", "Only ${host.totalRamMb / 1024} GB RAM; LMKD may kill the guest.")
        }
        if (!host.isArm64) {
            checks += Check(Level.BLOCKER, "host.abi", "Host is not arm64: guest userland ABI mismatch.")
        }

        return InspectionReport(checks)
    }

    private fun inspectAndroid(rootfs: File, profile: EnvironmentProfile, host: HostFacts): List<Check> {
        val out = mutableListOf<Check>()
        val buildProp = File(rootfs, "system/build.prop")
        if (!buildProp.isFile) {
            out += Check(Level.BLOCKER, "gsi.no_buildprop", "Not a GSI rootfs: missing system/build.prop")
            return out
        }

        val sdk = readProp(buildProp, "ro.build.version.sdk")
        val treble = readProp(buildProp, "ro.treble.enabled")
        val abilist = readProp(buildProp, "ro.product.cpu.abilist") ?: ""
        val guestName = readProp(buildProp, "ro.build.version.release") ?: "?"

        if (sdk == null) {
            out += Check(Level.BLOCKER, "gsi.no_sdk", "build.prop has no ro.build.version.sdk")
        } else if (sdk != host.sdkInt.toString()) {
            out += Check(
                Level.BLOCKER, "gsi.sdk_mismatch",
                "Guest is Android $guestName (SDK $sdk), host is SDK ${host.sdkInt}. The guest borrows the host " +
                    "/vendor partition (gralloc4 AIDL, mapper4, VNDK ${host.sdkInt - 1}), so only an SDK " +
                    "${host.sdkInt} system image can bind to it. Vendorized OEM builds (One UI, HyperOS, Pixel " +
                    "factory images) are not Treble GSIs and cannot be used at all.",
            )
        } else {
            out += Check(Level.OK, "gsi.sdk", "Guest SDK $sdk matches host VNDK generation")
        }

        if (treble != "true") {
            out += Check(Level.BLOCKER, "gsi.not_treble", "ro.treble.enabled != true: image is not a Treble GSI")
        }
        if (!abilist.contains("arm64-v8a")) {
            out += Check(Level.BLOCKER, "gsi.abi", "Guest abilist '$abilist' has no arm64-v8a")
        }
        if (!File(rootfs, "system/lib64/libEGL.so").isFile) {
            out += Check(
                Level.WARN, "gsi.no_egl",
                "system/lib64/libEGL.so absent: guest would fall back to software rendering.",
            )
        }
        if (!File(rootfs, "system/bin/app_process64").isFile) {
            out += Check(Level.WARN, "gsi.no_app_process", "system/bin/app_process64 absent: not a bootable system image")
        }
        if (!File(rootfs, "system/bin/servicemanager").isFile) {
            out += Check(Level.WARN, "gsi.no_servicemanager", "system/bin/servicemanager absent: guest services cannot start")
        }
        if (profile.renderer == Renderer.HOST_GLES) {
            out += Check(
                Level.WARN, "gfx.host_gles",
                "Adreno 619 path: guest EGL must be the host's /vendor libEGL_adreno.so and the guest gralloc must " +
                    "speak the host's AIDL gralloc4/mapper4. Guest HWC is unavailable (host SurfaceFlinger owns the " +
                    "display), so frames are composed offscreen and handed over as dmabuf.",
            )
        }
        return out
    }

    private fun inspectLinux(rootfs: File, profile: EnvironmentProfile): List<Check> {
        val out = mutableListOf<Check>()
        // Alpine's /bin/sh is an absolute symlink to /bin/busybox: it only resolves inside
        // the guest, so a plain exists() check would reject a perfectly good rootfs.
        val sh = File(rootfs, "bin/sh")
        val usrSh = File(rootfs, "usr/bin/sh")
        val hasShell = sh.exists() || usrSh.exists() || File(rootfs, "bin/busybox").isFile ||
            runCatching { java.nio.file.Files.isSymbolicLink(sh.toPath()) }.getOrDefault(false) ||
            runCatching { java.nio.file.Files.isSymbolicLink(usrSh.toPath()) }.getOrDefault(false)
        if (!hasShell) {
            out += Check(Level.BLOCKER, "linux.no_shell", "No /bin/sh or /bin/busybox in rootfs: not a Linux userland")
        }
        if (!File(rootfs, "etc/os-release").isFile && !File(rootfs, "etc/alpine-release").isFile) {
            out += Check(Level.WARN, "linux.no_osrelease", "No /etc/os-release: cannot verify guest distribution")
        }
        if (profile.renderer == Renderer.HOST_GLES) {
            out += Check(
                Level.BLOCKER, "gfx.glibc_bionic",
                "Host EGL/GLES are bionic binaries (/vendor/lib64/libEGL_adreno.so links libc.so, liblog, " +
                    "libcutils). A glibc/musl rootfs cannot dlopen them, so a Linux guest gets no Adreno " +
                    "acceleration at all. Use SWIFTSHADER here; hardware GLES is only reachable for a bionic " +
                    "guest, i.e. the Android-GSI container path.",
            )
        }
        return out
    }

    private fun readProp(file: File, key: String): String? = runCatching {
        file.useLines { lines ->
            lines.firstOrNull { it.startsWith("$key=") }?.substringAfter('=')?.trim()
        }
    }.getOrNull()
}
