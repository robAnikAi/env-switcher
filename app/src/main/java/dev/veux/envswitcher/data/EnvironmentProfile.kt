package dev.veux.envswitcher.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** What kind of guest userland lives in the rootfs directory. */
enum class GuestFamily {
    /** Treble GSI (Android) exploded into a directory. Needs CAP_SYS_ADMIN. */
    ANDROID_GSI,

    /** Plain Linux userland (Debian/Alpine/Ubuntu arm64). Runs under proot. */
    LINUX_ROOTFS,
}

/**
 * How the guest is isolated from the host.
 *
 * LXC_ROOT     : chroot + mount/pid/ipc namespaces, per-container binderfs, shared host /vendor.
 *                Requires root (CAP_SYS_ADMIN). The only mode that can boot an Android guest.
 * PROOT_ROOTLESS: ptrace-based user-space path translation + UID fake. No root, no mount().
 *                Cannot mount binderfs, therefore cannot run an Android framework.
 */
enum class RuntimeKind {
    PROOT_ROOTLESS,
    LXC_ROOT,
}

/** How guest pixels reach the host display. */
enum class Renderer {
    /** Host libEGL/libGLESv2 (Adreno 619 blob) in surfaceless mode, dmabuf handed to the manager. */
    HOST_GLES,

    /** Pure CPU raster (SwiftShader/llvmpipe). Slow, but proves the plumbing. */
    SWIFTSHADER,
}

/** Where the guest console is rendered in the manager UI. */
enum class DisplayBridge {
    /** MVP: console text only. */
    LOG_ONLY,

    /** Native gralloc/dmabuf bridge into a SurfaceView. Requires libguestbridge.so (not in MVP). */
    HARDWARE_SURFACE,
}

data class EnvironmentProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val rootfsPath: String,
    val guestFamily: GuestFamily = GuestFamily.ANDROID_GSI,
    val runtime: RuntimeKind = RuntimeKind.LXC_ROOT,
    val renderer: Renderer = Renderer.HOST_GLES,
    val displayBridge: DisplayBridge = DisplayBridge.LOG_ONLY,
    val width: Int = 720,
    val height: Int = 1280,
    val dpi: Int = 280,
    /** Extra host paths bind-mounted into the guest: "/host/path:/guest/path". */
    val binds: List<String> = emptyList(),
    /** Command executed inside the guest. Empty = runtime default. */
    val command: String = "",
    val notes: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("rootfsPath", rootfsPath)
        put("guestFamily", guestFamily.name)
        put("runtime", runtime.name)
        put("renderer", renderer.name)
        put("displayBridge", displayBridge.name)
        put("width", width)
        put("height", height)
        put("dpi", dpi)
        put("binds", JSONArray(binds))
        put("command", command)
        put("notes", notes)
    }

    companion object {
        fun fromJson(o: JSONObject): EnvironmentProfile = EnvironmentProfile(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
            name = o.optString("name", "unnamed"),
            rootfsPath = o.optString("rootfsPath", ""),
            guestFamily = runCatching { GuestFamily.valueOf(o.optString("guestFamily")) }
                .getOrDefault(GuestFamily.ANDROID_GSI),
            runtime = runCatching { RuntimeKind.valueOf(o.optString("runtime")) }
                .getOrDefault(RuntimeKind.LXC_ROOT),
            renderer = runCatching { Renderer.valueOf(o.optString("renderer")) }
                .getOrDefault(Renderer.HOST_GLES),
            displayBridge = runCatching { DisplayBridge.valueOf(o.optString("displayBridge")) }
                .getOrDefault(DisplayBridge.LOG_ONLY),
            width = o.optInt("width", 720),
            height = o.optInt("height", 1280),
            dpi = o.optInt("dpi", 280),
            binds = o.optJSONArray("binds")?.let { arr ->
                (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
            } ?: emptyList(),
            command = o.optString("command", ""),
            notes = o.optString("notes", ""),
        )
    }
}
