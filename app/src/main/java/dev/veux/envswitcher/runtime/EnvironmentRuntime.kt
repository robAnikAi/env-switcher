package dev.veux.envswitcher.runtime

import dev.veux.envswitcher.data.EnvironmentProfile
import dev.veux.envswitcher.data.RuntimeKind
import java.io.File

/** Raised when the requested isolation mode cannot be provided on this device. */
class RuntimeUnavailable(message: String) : IllegalStateException(message)

data class RuntimeContext(
    val rootfsPath: String,
    val sessionDir: File,
    val logFile: File,
    val onLog: (String) -> Unit,
)

/** A live guest process tree. Killing [process] is never enough on its own: stop() also cleans mounts. */
class RuntimeHandle(val process: Process, val label: String)

interface EnvironmentRuntime {
    val kind: RuntimeKind
    fun start(profile: EnvironmentProfile, ctx: RuntimeContext): RuntimeHandle

    /** Must be safe to call twice and safe to call after the process already exited. */
    fun stop(profile: EnvironmentProfile, handle: RuntimeHandle?)
}
