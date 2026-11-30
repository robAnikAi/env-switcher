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

    private companion object {
        /** Default command shipped by 0.2.0/0.2.1; replaced with an interactive shell. */
        const val LEGACY_BUNDLED_COMMAND = "cat /etc/os-release; id; uname -m; ls /"
    }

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

    /**
     * Seeds on first run, adds the bundled-environment profile when upgrading from 0.1.0, and
     * converts the old one-shot command into an interactive shell (0.2.x ran a command and exited).
     */
    fun ensureSeeded(): List<EnvironmentProfile> {
        val existing = load()
        if (existing.isEmpty()) {
            val seeded = defaults()
            save(seeded)
            return seeded
        }
        var changed = false
        val normalised = existing.map { profile ->
            if (profile.rootfsPath.endsWith("/envs/alpine") && profile.command.trim() == LEGACY_BUNDLED_COMMAND) {
                changed = true
                profile.copy(command = "")
            } else {
                profile
            }
        }.toMutableList()
        if (normalised.none { it.rootfsPath.endsWith("/envs/alpine") }) {
            normalised += bundledAlpine()
            changed = true
        }
        if (changed) {
            save(normalised)
            return normalised
        }
        return existing
    }

    /**
     * The environment that works with zero preparation: the Alpine rootfs is unpacked from
     * the APK by RootfsProvisioner, proot is bundled as native libs.
     */
    fun bundledAlpine(): EnvironmentProfile = EnvironmentProfile(
        name = "Alpine 3.20 (встроенный, без root)",
        rootfsPath = "\${FILES}/envs/alpine",
        guestFamily = GuestFamily.LINUX_ROOTFS,
        runtime = RuntimeKind.PROOT_ROOTLESS,
        renderer = Renderer.SWIFTSHADER,
        displayBridge = DisplayBridge.LOG_ONLY,
        command = "",
        notes = "rootfs и proot поставляются внутри APK: распаковываются при первом запуске, " +
            "интернет и adb не нужны. Пустая команда = интерактивный shell: введите команду " +
            "в поле внизу экрана сессии. Работает под UID приложения, без root.",
    )

    fun defaults(): List<EnvironmentProfile> = listOf(
        bundledAlpine(),
        EnvironmentProfile(
            name = "AOSP 13 GSI (root, LXC)",
            rootfsPath = "/data/local/tmp/envswitcher/gsi-aosp13",
            guestFamily = GuestFamily.ANDROID_GSI,
            runtime = RuntimeKind.LXC_ROOT,
            renderer = Renderer.HOST_GLES,
            displayBridge = DisplayBridge.LOG_ONLY,
            command = "/system/bin/servicemanager",
            notes = "Нужен root и распакованный SDK-33 GSI (docs/IMAGE-PREP.md §1). " +
                "Это единственный путь к Android-гостю: proot не умеет binderfs.",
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
