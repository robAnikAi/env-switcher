package dev.veux.envswitcher.core

import android.content.Context
import java.io.File

/** Path helpers. `${FILES}` / `${EXTERNAL}` are expanded from the profile JSON. */
object Paths {

    fun resolve(context: Context, raw: String): String = raw
        .replace("\${FILES}", context.filesDir.absolutePath)
        .replace("\${EXTERNAL}", (context.getExternalFilesDir(null) ?: context.filesDir).absolutePath)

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
