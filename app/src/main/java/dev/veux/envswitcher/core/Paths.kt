package dev.veux.envswitcher.core

import android.content.Context
import java.io.File

/** Path helpers. `${FILES}` / `${EXTERNAL}` are expanded from the profile JSON. */
object Paths {

    /**
     * Pure form, so it can be unit-tested without an Android Context. This is the single
     * place where placeholders become real paths: every consumer (preflight, runtime, UI)
     * must go through it, otherwise a profile looks "missing" even though it exists.
     */
    fun expand(raw: String, filesDir: String, externalDir: String): String = raw
        .replace("\${FILES}", filesDir)
        .replace("\${EXTERNAL}", externalDir)

    fun resolve(context: Context, raw: String): String = expand(
        raw,
        context.filesDir.absolutePath,
        (context.getExternalFilesDir(null) ?: context.filesDir).absolutePath,
    )

    fun envRoot(context: Context): File = File(context.filesDir, "envs").also { it.mkdirs() }

    fun sessionDir(context: Context, id: String): File =
        File(context.filesDir, "sessions/$id").also { it.mkdirs() }

    fun logFile(context: Context, id: String): File =
        File(context.filesDir, "logs").also { it.mkdirs() }
            .let { File(it, "$id.log") }

    /** Absolute path of a root-side script staged from assets. Readable by root, not executable by the app. */
    fun stagedScript(context: Context, name: String): File {
        val dir = File(context.filesDir, "scripts").also { it.mkdirs() }
        val target = File(dir, name)
        val needsCopy = !target.isFile || target.length() == 0L
        if (needsCopy) {
            context.assets.open("scripts/$name").use { input ->
                target.outputStream().use { out -> input.copyTo(out) }
            }
        }
        target.setReadable(true, false)
        target.setExecutable(true, false)
        return target
    }

    fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
