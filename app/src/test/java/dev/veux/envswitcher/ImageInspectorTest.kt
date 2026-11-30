package dev.veux.envswitcher

import dev.veux.envswitcher.core.HostFacts
import dev.veux.envswitcher.core.ImageInspector
import dev.veux.envswitcher.core.Paths
import dev.veux.envswitcher.data.EnvironmentProfile
import dev.veux.envswitcher.data.GuestFamily
import dev.veux.envswitcher.data.Renderer
import dev.veux.envswitcher.data.RuntimeKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Regression tests for the 0.2.0 bug where the preflight inspected the raw
 * "${FILES}/envs/alpine" string instead of the resolved path, so a correctly
 * provisioned environment could never be launched.
 */
class ImageInspectorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun host(sdk: Int = 33, rooted: Boolean = false) = HostFacts(
        sdkInt = sdk,
        abis = listOf("arm64-v8a", "armeabi-v7a", "armeabi"),
        kernelVersion = "5.4.289-qgki-gf797fc1298e4",
        socModel = "SM6375",
        hardware = "qcom",
        deviceModel = "Xiaomi 2201116SG",
        manufacturer = "Xiaomi",
        totalRamMb = 7500,
        kvmPresent = false,
        binderfsPresent = true,
        binderDevicePresent = true,
        selinuxEnforcing = false,
        suPath = if (rooted) "/system/bin/su" else null,
        miuiVersion = "V816",
        displayName = "V816",
    )

    private fun alpineRootfs(files: File): File {
        val rootfs = File(files, "envs/alpine")
        File(rootfs, "bin").mkdirs()
        File(rootfs, "etc").mkdirs()
        File(rootfs, "bin/busybox").writeText("")
        File(rootfs, "etc/os-release").writeText("NAME=\"Alpine Linux\"\n")
        return rootfs
    }

    private fun gsiRootfs(dir: File, sdk: Int): File {
        File(dir, "system/bin").mkdirs()
        File(dir, "system/build.prop").writeText(
            buildString {
                appendLine("ro.build.version.sdk=$sdk")
                appendLine("ro.treble.enabled=true")
                appendLine("ro.product.cpu.abilist=arm64-v8a,armeabi-v7a,armeabi")
            },
        )
        File(dir, "system/lib64").mkdirs()
        File(dir, "system/lib64/libEGL.so").writeText("")
        File(dir, "system/bin/app_process64").writeText("")
        File(dir, "system/bin/servicemanager").writeText("")
        return dir
    }

    private fun alpineProfile() = EnvironmentProfile(
        name = "Alpine 3.20 (встроенный, без root)",
        rootfsPath = "\${FILES}/envs/alpine",
        guestFamily = GuestFamily.LINUX_ROOTFS,
        runtime = RuntimeKind.PROOT_ROOTLESS,
        renderer = Renderer.SWIFTSHADER,
    )

    private fun resolver(files: File): (String) -> String =
        { raw -> Paths.expand(raw, files.absolutePath, files.absolutePath) }

    @Test
    fun `provisioned bundled alpine passes preflight`() {
        val files = tmp.newFolder("files")
        alpineRootfs(files)

        val report = ImageInspector.inspect(alpineProfile(), host(), resolver(files))

        assertTrue(
            "blockers: " + report.blockers.joinToString { it.code },
            report.canLaunch,
        )
    }

    @Test
    fun `raw placeholder without resolution is blocked - this was the shipped bug`() {
        val files = tmp.newFolder("files")
        alpineRootfs(files)

        val report = ImageInspector.inspect(alpineProfile(), host()) { it }

        assertFalse(report.canLaunch)
        assertTrue(report.blockers.any { it.code == "rootfs.missing" })
    }

    @Test
    fun `alpine is rejected for host GLES because the host EGL is bionic`() {
        val files = tmp.newFolder("files")
        alpineRootfs(files)

        val report = ImageInspector.inspect(
            alpineProfile().copy(renderer = Renderer.HOST_GLES),
            host(),
            resolver(files),
        )

        assertFalse(report.canLaunch)
        assertTrue(report.blockers.any { it.code == "gfx.glibc_bionic" })
    }

    @Test
    fun `android guest under proot is blocked`() {
        val files = tmp.newFolder("files")
        val rootfs = gsiRootfs(files, 33)

        val report = ImageInspector.inspect(
            EnvironmentProfile(
                name = "gsi",
                rootfsPath = rootfs.absolutePath,
                guestFamily = GuestFamily.ANDROID_GSI,
                runtime = RuntimeKind.PROOT_ROOTLESS,
            ),
            host(),
            { it },
        )

        assertFalse(report.canLaunch)
        assertTrue(report.blockers.any { it.code == "runtime.proot_android" })
    }

    @Test
    fun `android guest with mismatching SDK is blocked`() {
        val files = tmp.newFolder("files")
        val rootfs = gsiRootfs(files, 31)

        val report = ImageInspector.inspect(
            EnvironmentProfile(
                name = "gsi14",
                rootfsPath = rootfs.absolutePath,
                guestFamily = GuestFamily.ANDROID_GSI,
                runtime = RuntimeKind.LXC_ROOT,
            ),
            host(rooted = true),
            { it },
        )

        assertFalse(report.canLaunch)
        assertTrue(report.blockers.any { it.code == "gsi.sdk_mismatch" })
    }

    @Test
    fun `matching SDK GSI is launchable when root is present`() {
        val files = tmp.newFolder("files")
        val rootfs = gsiRootfs(files, 33)

        val report = ImageInspector.inspect(
            EnvironmentProfile(
                name = "gsi13",
                rootfsPath = rootfs.absolutePath,
                guestFamily = GuestFamily.ANDROID_GSI,
                runtime = RuntimeKind.LXC_ROOT,
            ),
            host(rooted = true),
            { it },
        )

        assertTrue(
            "blockers: " + report.blockers.joinToString { it.code },
            report.canLaunch,
        )
    }

    @Test
    fun `LXC without root is blocked`() {
        val files = tmp.newFolder("files")
        val rootfs = gsiRootfs(files, 33)

        val report = ImageInspector.inspect(
            EnvironmentProfile(
                name = "gsi13",
                rootfsPath = rootfs.absolutePath,
                guestFamily = GuestFamily.ANDROID_GSI,
                runtime = RuntimeKind.LXC_ROOT,
            ),
            host(rooted = false),
            { it },
        )

        assertFalse(report.canLaunch)
        assertTrue(report.blockers.any { it.code == "root.missing" })
    }
}
