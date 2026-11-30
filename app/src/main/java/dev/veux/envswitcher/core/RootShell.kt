package dev.veux.envswitcher.core

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Thin wrapper around `su -c` and plain process execution. There is no attempt to
 * hide a failed elevation: every call returns the raw exit code and both streams.
 */
object RootShell {

    data class Result(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val timedOut: Boolean = false,
    ) {
        val ok: Boolean get() = exitCode == 0 && !timedOut
        fun describe(): String = buildString {
            append("exit=$exitCode${if (timedOut) " (timeout)" else ""}")
            if (stdout.isNotBlank()) append("\nstdout: ").append(stdout.trim())
            if (stderr.isNotBlank()) append("\nstderr: ").append(stderr.trim())
        }
    }

    private val suCandidates = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/debug_ramdisk/su",
        "/product/bin/su",
        "/data/adb/magisk/su",
    )

    fun findSu(): String? = suCandidates.firstOrNull { File(it).canExecute() }

    fun run(argv: List<String>, timeoutSec: Long = 30): Result {
        var process: Process? = null
        return try {
            process = ProcessBuilder(argv).start()
            val out = StringBuilder()
            val err = StringBuilder()
            val tOut = Thread { runCatching { out.append(process!!.inputStream.bufferedReader().readText()) } }
            val tErr = Thread { runCatching { err.append(process!!.errorStream.bufferedReader().readText()) } }
            tOut.start(); tErr.start()
            val finished = process.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            tOut.join(1500); tErr.join(1500)
            Result(
                exitCode = if (finished) process.exitValue() else -1,
                stdout = out.toString(),
                stderr = err.toString(),
                timedOut = !finished,
            )
        } catch (t: Throwable) {
            Result(exitCode = -1, stdout = "", stderr = t.message ?: t::class.java.simpleName)
        } finally {
            process?.let { if (it.isAlive) it.destroyForcibly() }
        }
    }

    /** Runs a shell snippet as root. Fails closed when no su binary exists. */
    fun runRoot(script: String, timeoutSec: Long = 30): Result {
        val su = findSu() ?: return Result(-1, "", "no su binary (device is not rooted)")
        return run(listOf(su, "-c", script), timeoutSec)
    }

    fun isReallyRooted(): Boolean =
        runRoot("id -u", 10).stdout.trim() == "0"
}
