package dev.veux.envswitcher.core

import android.os.Build
import java.io.File

/**
 * Facts read from the host device. Everything the launcher is allowed to assume
 * about the host is captured here once, so the compatibility rules stay pure.
 */
data class HostFacts(
    val sdkInt: Int,
    val abis: List<String>,
    val kernelVersion: String,
    val socModel: String,
    val hardware: String,
    val deviceModel: String,
    val manufacturer: String,
    val totalRamMb: Long,
    val kvmPresent: Boolean,
    val binderfsPresent: Boolean,
    val binderDevicePresent: Boolean,
    val selinuxEnforcing: Boolean,
    val suPath: String?,
    val miuiVersion: String?,
    val displayName: String,
) {
    val isArm64: Boolean get() = abis.any { it == "arm64-v8a" }
    val isRooted: Boolean get() = suPath != null
    val isMiui: Boolean
        get() = miuiVersion != null ||
            displayName.contains("MIUI", true) ||
            displayName.contains("HyperOS", true)

    fun summary(): String = buildString {
        append("Android $sdkInt · kernel $kernelVersion · ${socModel.ifBlank { hardware }}\n")
        append("${abis.joinToString("/")} · ${totalRamMb / 1024} GB RAM · ${deviceModel}\n")
        append("KVM: ${if (kvmPresent) "yes" else "NO"} · binderfs: ${if (binderfsPresent) "yes" else "no"}")
        append(" · SELinux: ${if (selinuxEnforcing) "enforcing" else "permissive"}")
        append(" · root: ${suPath ?: "no"}")
        if (isMiui) append(" · ${miuiVersion ?: "MIUI/HyperOS"}")
    }

    companion object {
        fun probe(): HostFacts {
            val su = RootShell.findSu()
            return HostFacts(
                sdkInt = Build.VERSION.SDK_INT,
                abis = Build.SUPPORTED_ABIS.toList(),
                kernelVersion = System.getProperty("os.version") ?: "unknown",
                socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else "",
                hardware = Build.HARDWARE,
                deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
                manufacturer = Build.MANUFACTURER,
                totalRamMb = readTotalRamMb(),
                kvmPresent = File("/dev/kvm").exists(),
                binderfsPresent = File("/dev/binderfs").isDirectory,
                binderDevicePresent = File("/dev/binder").exists(),
                selinuxEnforcing = readSelinuxEnforcing(),
                suPath = su,
                miuiVersion = getprop("ro.miui.ui.version.name"),
                displayName = Build.DISPLAY,
            )
        }

        private fun readTotalRamMb(): Long = runCatching {
            File("/proc/meminfo").useLines { lines ->
                val line = lines.firstOrNull { it.startsWith("MemTotal:") } ?: return@useLines 0L
                Regex("(\\d+)").find(line)?.groupValues?.get(1)?.toLong()?.div(1024) ?: 0L
            }
        }.getOrDefault(0L)

        private fun readSelinuxEnforcing(): Boolean = runCatching {
            File("/sys/fs/selinux/enforce").readText().trim() == "1"
        }.getOrDefault(false)

        private fun getprop(key: String): String? = runCatching {
            val p = ProcessBuilder("/system/bin/getprop", key).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText().trim()
            p.waitFor()
            out.ifBlank { null }
        }.getOrNull()
    }
}
