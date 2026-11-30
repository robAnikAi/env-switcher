package dev.veux.envswitcher.core

import android.content.Context
import java.io.File

/**
 * Creates a runnable guest rootfs from files bundled inside the APK.
 *
 * This exists because the MVP previously required `adb push` (or a rooted shell) just to
 * get a rootfs onto the device - i.e. it could not be used by someone who only has the
 * APK. The bundled Alpine minirootfs is small (3.9 MB) and needs no root: it is extracted
 * with toybox `tar` into the app sandbox and executed through the bundled proot.
 */
class RootfsProvisioner(private val context: Context) {

    data class Result(val rootfs: File, val freshlyInstalled: Boolean)

    fun ensureAlpine(target: File = alpineDir(context)): Result {
        val busybox = File(target, "bin/busybox")
        val marker = File(target, ".envswitcher-provisioned")
        if (busybox.isFile && marker.isFile) return Result(target, false)

        target.mkdirs()
        val archive = File(context.cacheDir, "alpine-minirootfs.bin")
        context.assets.open(ASSET_ROOTFS).use { input ->
            archive.outputStream().use { out -> input.copyTo(out) }
        }

        val tar = File("/system/bin/tar")
        if (!tar.canExecute()) {
            throw IllegalStateException("/system/bin/tar is missing: cannot unpack the bundled rootfs")
        }
        // aapt2 decompresses and renames ".tar.gz" assets, so the bundle is stored as
        // ".bin" and its real container format is detected here instead of assumed.
        val gzipped = looksGzipped(archive)
        val process = ProcessBuilder(
            tar.absolutePath,
            if (gzipped) "-xzf" else "-xf",
            archive.absolutePath, "-C", target.absolutePath,
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        val exit = process.waitFor()
        archive.delete()

        if (exit != 0) {
            throw IllegalStateException("tar exited $exit: ${output.takeLast(500)}")
        }
        // Alpine's /bin/sh is an absolute symlink to /bin/busybox: it is valid *inside* the
        // guest, but does not resolve from the host, so the completeness check uses busybox.
        if (!File(target, "bin/busybox").isFile) {
            throw IllegalStateException("rootfs is incomplete: bin/busybox is missing after unpacking")
        }
        marker.writeText(
            "source=alpine-minirootfs-3.20.9-aarch64.tar.gz\n" +
                "upstream-sha256=$ASSET_SHA256\n" +
                "container=${if (gzipped) "gzip" else "tar"}\n" +
                "unpacked=${System.currentTimeMillis()}\n",
        )
        return Result(target, true)
    }

    companion object {
        private const val ASSET_ROOTFS = "rootfs/alpine-minirootfs.bin"
        private const val ASSET_SHA256 =
            "7e8b4adbf33b1363b90b50e614bbe7bf3d2c8863f9f1718cbc65a883b27c2f43"

        fun alpineDir(context: Context): File = File(Paths.envRoot(context), "alpine")

        internal fun looksGzipped(file: File): Boolean = runCatching {
            file.inputStream().use { stream ->
                val magic = ByteArray(2)
                stream.read(magic) == 2 && magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte()
            }
        }.getOrDefault(false)
    }
}
