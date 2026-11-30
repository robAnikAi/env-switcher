package dev.veux.envswitcher.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.veux.envswitcher.MainActivity
import dev.veux.envswitcher.R
import dev.veux.envswitcher.core.HostFacts
import dev.veux.envswitcher.core.ImageInspector
import dev.veux.envswitcher.core.Paths
import dev.veux.envswitcher.data.EnvironmentProfile
import dev.veux.envswitcher.data.ProfileRepository
import dev.veux.envswitcher.data.RuntimeKind
import dev.veux.envswitcher.runtime.EnvironmentRuntime
import dev.veux.envswitcher.runtime.LxcRuntime
import dev.veux.envswitcher.runtime.ProotRuntime
import dev.veux.envswitcher.runtime.RuntimeContext
import dev.veux.envswitcher.runtime.RuntimeHandle
import dev.veux.envswitcher.runtime.RuntimeUnavailable
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns exactly one guest process at a time. Being a foreground service is not
 * cosmetic on MIUI/HyperOS: without it the guest is frozen or killed within
 * seconds of the screen turning off.
 */
class EnvironmentService : Service() {

    companion object {
        private const val CHANNEL_ID = "env-session"
        private const val NOTIFICATION_ID = 42
        private const val ACTION_START = "dev.veux.envswitcher.action.START"
        private const val ACTION_STOP = "dev.veux.envswitcher.action.STOP"
        private const val EXTRA_PROFILE_ID = "profile_id"

        fun start(context: Context, profileId: String) {
            val intent = Intent(context, EnvironmentService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_PROFILE_ID, profileId)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, EnvironmentService::class.java).setAction(ACTION_STOP)
            ContextCompat.startForegroundService(context, intent)
        }
    }

    private var handle: RuntimeHandle? = null
    private var runtime: EnvironmentRuntime? = null
    private var activeProfile: EnvironmentProfile? = null
    private var worker: Thread? = null
    private var foregroundStarted = false
    private val stopRequested = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val profileId = intent.getStringExtra(EXTRA_PROFILE_ID)
                if (profileId == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                ensureForeground("Preparing environment…")
                if (worker?.isAlive == true) {
                    SessionBus.log("[service] a session is already running; stop it first")
                    return START_NOT_STICKY
                }
                worker = Thread({ runSession(profileId) }, "env-session").also { it.start() }
            }

            ACTION_STOP -> {
                ensureForeground("Stopping environment…")
                SessionBus.update { it.copy(status = SessionState.Status.STOPPING) }
                stopRequested.set(true)
                Thread({
                    stopSession()
                    finishService()
                }, "env-stop").start()
            }

            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // Never leave mounts or a guest process behind when the service dies.
        runCatching { stopSession() }
        super.onDestroy()
    }

    // ---------------------------------------------------------------- session

    private fun runSession(profileId: String) {
        val repo = ProfileRepository(this)
        val profile = repo.load().firstOrNull { it.id == profileId }
        if (profile == null) {
            fail("Profile $profileId not found")
            return
        }
        activeProfile = profile
        SessionBus.reset()
        SessionBus.update {
            it.copy(
                status = SessionState.Status.PREPARING,
                profileId = profile.id,
                profileName = profile.name,
                startedAt = System.currentTimeMillis(),
            )
        }

        val host = HostFacts.probe()
        val report = ImageInspector.inspect(profile, host) { Paths.resolve(this@EnvironmentService, it) }
        report.checks.filter { it.level != dev.veux.envswitcher.core.Level.OK }
            .forEach { SessionBus.log("[check:${it.level}] ${it.code}: ${it.message}") }
        if (!report.canLaunch) {
            fail("Pre-flight failed:\n" + report.blockers.joinToString("\n") { "• ${it.message}" })
            return
        }

        val logFile = Paths.logFile(this, profile.id)
        val ctx = RuntimeContext(
            rootfsPath = Paths.resolve(this, profile.rootfsPath),
            sessionDir = Paths.sessionDir(this, profile.id),
            logFile = logFile,
            onLog = { line -> SessionBus.log(line) },
        )

        val rt: EnvironmentRuntime = when (profile.runtime) {
            RuntimeKind.PROOT_ROOTLESS -> ProotRuntime(applicationContext)
            RuntimeKind.LXC_ROOT -> LxcRuntime(applicationContext)
        }
        runtime = rt
        val resolved = profile.copy(rootfsPath = ctx.rootfsPath)

        try {
            handle = rt.start(resolved, ctx)
            SessionBus.update {
                it.copy(status = SessionState.Status.RUNNING, runtimeLabel = handle?.label ?: rt.kind.name)
            }
            // Interactive console: UI lines go to the guest's stdin while it is alive.
            SessionBus.bindInput { line ->
                val stream = handle?.process?.outputStream
                if (stream == null) {
                    false
                } else {
                    runCatching {
                        stream.write((line + "\n").toByteArray())
                        stream.flush()
                        true
                    }.getOrDefault(false)
                }
            }
            updateNotification("${profile.name} running")
        } catch (e: RuntimeUnavailable) {
            fail(e.message ?: "runtime unavailable")
            return
        } catch (t: Throwable) {
            fail("launch failed: ${t.message ?: t::class.java.simpleName}")
            return
        }

        val process = handle?.process ?: run {
            fail("runtime returned no process")
            return
        }
        logFile.appendText("--- session ${System.currentTimeMillis()} ---\n")
        logFile.appendText("[cmd] ${runtime?.kind} ${ctx.rootfsPath}\n")

        runCatching {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    SessionBus.log(line)
                    if (line.isNotBlank()) runCatching { logFile.appendText(line + "\n") }
                }
            }
        }

        val exit = runCatching { process.waitFor() }.getOrDefault(-1)
        runCatching { rt.stop(resolved, handle) }
        handle = null

        if (stopRequested.get()) {
            SessionBus.update {
                it.copy(status = SessionState.Status.EXITED, exitCode = exit, message = "stopped by user")
            }
        } else {
            SessionBus.update {
                it.copy(
                    status = if (exit == 0) SessionState.Status.EXITED else SessionState.Status.FAILED,
                    exitCode = exit,
                    message = if (exit == 0) "guest exited" else "guest exited with code $exit",
                )
            }
        }
        finishService()
    }

    private fun stopSession() {
        val profile = activeProfile ?: return
        val rt = runtime ?: return
        val h = handle
        runCatching { rt.stop(profile, h) }
        handle = null
    }

    private fun fail(message: String) {
        SessionBus.log("[error] $message")
        SessionBus.update { it.copy(status = SessionState.Status.FAILED, message = message) }
        finishService()
    }

    private fun finishService() {
        SessionBus.bindInput(null)
        if (foregroundStarted) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        stopSelf()
    }

    // ----------------------------------------------------------- notification

    private fun ensureForeground(text: String) {
        createChannel()
        val notification = buildNotification(text)
        if (!foregroundStarted) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
            foregroundStarted = true
        } else {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        if (!foregroundStarted) return
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text)) }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this,
            2,
            Intent(this, EnvironmentService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Stop environment", stop)
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.session_channel), NotificationManager.IMPORTANCE_LOW),
            )
        }
    }
}
