package dev.veux.envswitcher

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.veux.envswitcher.core.HostFacts
import dev.veux.envswitcher.core.ImageInspector
import dev.veux.envswitcher.core.InspectionReport
import dev.veux.envswitcher.core.Paths
import dev.veux.envswitcher.core.RootfsProvisioner
import dev.veux.envswitcher.data.EnvironmentProfile
import dev.veux.envswitcher.data.ProfileRepository
import dev.veux.envswitcher.service.EnvironmentService
import dev.veux.envswitcher.service.SessionBus
import dev.veux.envswitcher.service.SessionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class SetupStatus { PENDING, READY, FAILED }

data class SetupState(
    val status: SetupStatus = SetupStatus.PENDING,
    val detail: String = "",
)

class ManagerViewModel(application: Application) : AndroidViewModel(application) {

    private val app: Application = application
    private val repo = ProfileRepository(application)

    private val filesDirPath: String = application.filesDir.absolutePath
    private val externalDirPath: String =
        (application.getExternalFilesDir(null) ?: application.filesDir).absolutePath

    val host: HostFacts = HostFacts.probe()

    private val _profiles = MutableStateFlow(repo.ensureSeeded())
    val profiles: StateFlow<List<EnvironmentProfile>> = _profiles.asStateFlow()

    /**
     * Bumped when the on-disk rootfs changes, so the UI recomputes preflight results even
     * though the profile list itself is unchanged.
     */
    private val _rootfsRevision = MutableStateFlow(0)
    val rootfsRevision: StateFlow<Int> = _rootfsRevision.asStateFlow()

    private val _setup = MutableStateFlow(SetupState())
    val setup: StateFlow<SetupState> = _setup.asStateFlow()

    val session: StateFlow<SessionState> = SessionBus.state
    val log: StateFlow<List<String>> = SessionBus.log

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    init {
        provisionBundledRootfs()
    }

    /** Single entry point for turning a stored profile path into a real one. */
    fun resolvePath(raw: String): String = Paths.expand(raw, filesDirPath, externalDirPath)

    /** True when the bundled environment has not been unpacked yet. */
    fun isBundledRootfsMissing(): Boolean =
        !File(RootfsProvisioner.alpineDir(app), "bin/busybox").isFile

    /** Unpacks the bundled Alpine rootfs. No network, no adb, no root. */
    fun provisionBundledRootfs() {
        _setup.value = SetupState(SetupStatus.PENDING, "распаковка встроенного Alpine…")
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { RootfsProvisioner(app).ensureAlpine() }
            }
            outcome.onSuccess { result ->
                val message = (if (result.freshlyInstalled) "распакован в " else "готов: ") +
                    result.rootfs.absolutePath
                _setup.value = SetupState(SetupStatus.READY, message)
                if (result.freshlyInstalled) {
                    SessionBus.log("[setup] Alpine rootfs unpacked to ${result.rootfs.absolutePath}")
                }
                _rootfsRevision.value += 1
                _profiles.value = repo.load()
            }.onFailure { failure ->
                _setup.value = SetupState(
                    SetupStatus.FAILED,
                    failure.message ?: failure::class.java.simpleName,
                )
                _error.value = "Не удалось распаковать встроенный rootfs:\n${failure.message}"
            }
        }
    }

    fun inspection(profile: EnvironmentProfile): InspectionReport =
        ImageInspector.inspect(profile, host, ::resolvePath)

    fun save(profile: EnvironmentProfile) {
        _profiles.value = repo.upsert(
            profile.copy(
                rootfsPath = profile.rootfsPath.trim(),
                name = profile.name.trim().ifBlank { "unnamed" },
            ),
        )
    }

    fun delete(id: String) {
        _profiles.value = repo.delete(id)
    }

    /** Returns true when the session service was started. */
    fun launch(profile: EnvironmentProfile): Boolean {
        val report = inspection(profile)
        if (!report.canLaunch) {
            _error.value = "Refusing to launch “${profile.name}”:\n" +
                report.blockers.joinToString("\n") { "• ${it.message}" }
            return false
        }
        _error.value = null
        SessionBus.reset()
        EnvironmentService.start(app, profile.id)
        return true
    }

    fun stop() = EnvironmentService.stop(app)

    fun dismissError() {
        _error.value = null
    }
}
