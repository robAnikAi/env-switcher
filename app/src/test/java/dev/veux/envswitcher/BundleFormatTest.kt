package dev.veux.envswitcher

import dev.veux.envswitcher.core.RootfsProvisioner
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * Guards the packaging quirks that broke the bundle before release:
 * aapt2 decompressed the ".tar.gz" asset, and jniLibs only packages "*.so".
 */
class BundleFormatTest {

    private val module = File(".").absoluteFile
    private val asset = module.resolve("src/main/assets/rootfs/alpine-minirootfs.bin")

    @Test
    fun `bundled rootfs is present and still gzipped`() {
        assertTrue("missing ${asset.path}", asset.isFile)
        assertTrue("unexpectedly small: ${asset.length()}", asset.length() > 1_000_000)
        assertTrue("gzip magic lost", RootfsProvisioner.looksGzipped(asset))
    }

    @Test
    fun `bundled rootfs inflates to an alpine userland`() {
        val bytes = GZIPInputStream(asset.inputStream().buffered()).use { it.readBytes() }
        assertTrue("inflated size ${bytes.size}", bytes.size > 5_000_000)
        val text = String(bytes, Charsets.ISO_8859_1)
        listOf("bin/busybox", "etc/os-release", "lib/ld-musl-aarch64.so.1").forEach { entry ->
            assertTrue("tar entry missing: $entry", text.contains(entry))
        }
        assertTrue("not an Alpine release", text.contains("Alpine Linux"))
    }

    @Test
    fun `plain non gzip file is not detected as gzip`() {
        val tmp = File.createTempFile("plain", ".bin")
        try {
            tmp.writeText("not a gzip stream")
            assertFalse(RootfsProvisioner.looksGzipped(tmp))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `all four proot native libraries are packaged sources`() {
        val jni = module.resolve("src/main/jniLibs/arm64-v8a")
        listOf("libproot.so", "libproot_loader.so", "libtalloc.so", "libandroid-shmem.so").forEach { name ->
            val file = File(jni, name)
            assertTrue("missing $name", file.isFile)
            val magic = file.inputStream().use { stream -> ByteArray(4).also { stream.read(it) } }
            assertTrue(
                "$name is not an ELF (magic=${magic.joinToString(",")})",
                magic[0] == 0x7f.toByte() && magic[1] == 'E'.code.toByte() &&
                    magic[2] == 'L'.code.toByte() && magic[3] == 'F'.code.toByte(),
            )
        }
    }
}
