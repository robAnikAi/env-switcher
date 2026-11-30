package dev.veux.envswitcher.data

import android.content.Context
import org.json.JSONArray
import java.io.File

/**
 * Profiles are a flat JSON file in the app sandbox. Deliberately no Room:
 * the file is small, human-inspectable and survives via `adb backup`/`run-as`.
 */
class ProfileRepository(context: Context) {

    private val file = File(context.filesDir, "profiles.json")

    fun load(): List<EnvironmentProfile> = runCatching {
        if (!file.isFile) return@runCatching emptyList()
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map { EnvironmentProfile.fromJson(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun save(profiles: List<EnvironmentProfile>) {
        val arr = JSONArray()
        profiles.forEach { arr.put(it.toJson()) }
        file.parentFile?.mkdirs()
        file.writeText(arr.toString(2))
    }

    /** Seeds profiles on first run. Paths use ${FILES} so the app dir is portable. */
    fun ensureSeeded(): List<EnvironmentProfile> {
        val existing = load()
        if (existing.isNotEmpty()) return existing
        val seeded = defaults()
        save(seeded)
        return seeded
    }

    fun defaults(): List<EnvironmentProfile> = listOf(
        EnvironmentProfile(
            name = "AOSP 13 GSI (root, LXC)",
            rootfsPath = "/data/local/tmp/envswitcher/gsi-aosp13",
            guestFamily = GuestFamily.ANDROID_GSI,
            runtime = RuntimeKind.LXC_ROOT,
            renderer = Renderer.HOST_GLES,
            displayBridge = DisplayBridge.LOG_ONLY,
            command = "/system/bin/servicemanager",
            notes = "Stage-1 boot only. Push an exploded SDK-33 GSI here (see docs/IMAGE-PREP.md).",
        ),
        EnvironmentProfile(
            name = "Ubuntu 24.04 arm64 (proot, no root)",
            rootfsPath = "\${FILES}/envs/ubuntu",
            guestFamily = GuestFamily.LINUX_ROOTFS,
            runtime = RuntimeKind.PROOT_ROOTLESS,
            renderer = Renderer.SWIFTSHADER,
            displayBridge = DisplayBridge.LOG_ONLY,
            command = "id; uname -a; cat /etc/os-release",
            notes = "Runs unprivileged: demonstrates the full launch/stop/exit cycle on a non-rooted device. " +
                "No Adreno acceleration here - host EGL is bionic-only (see docs/ARCHITECTURE.md §5).",
        ),
    )

    fun upsert(profile: EnvironmentProfile): List<EnvironmentProfile> {
        val all = load().toMutableList()
        val idx = all.indexOfFirst { it.id == profile.id }
        if (idx >= 0) all[idx] = profile else all.add(profile)
        save(all)
        return all
    }

    fun delete(id: String): List<EnvironmentProfile> {
        val all = load().filterNot { it.id == id }
        save(all)
        return all
    }
}
