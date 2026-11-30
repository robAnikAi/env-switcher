package dev.veux.envswitcher

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.veux.envswitcher.core.HostFacts
import dev.veux.envswitcher.core.ImageInspector
import dev.veux.envswitcher.core.InspectionReport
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

class ManagerViewModel(application: Application) : AndroidViewModel(application) {

    private val repo = ProfileRepository(application)

    val host: HostFacts = HostFacts.probe()

    private val _profiles = MutableStateFlow(repo.ensureSeeded())
    val profiles: StateFlow<List<EnvironmentProfile>> = _profiles.asStateFlow()

    /**
     * Bumped when the on-disk rootfs changes, so the UI recomputes preflight results even
     * though the profile list itself is unchanged.
     */
    private val _rootfsRevision = MutableStateFlow(0)
    val rootfsRevision: StateFlow<Int> = _rootfsRevision.asStateFlow()

    val session: StateFlow<SessionState> = SessionBus.state
    val log: StateFlow<List<String>> = SessionBus.log

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    init {
        provisionBundledRootfs()
    }

    /** Unpacks the bundled Alpine rootfs on first launch. No network, no adb, no root. */
    private fun provisionBundledRootfs() {
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { RootfsProvisioner(getApplication()).ensureAlpine() }
            }
            outcome.onSuccess { result ->
                if (result.freshlyInstalled) {
                    SessionBus.log("[setup] Alpine rootfs unpacked to ${result.rootfs.absolutePath}")
                }
                _rootfsRevision.value += 1
                _profiles.value = repo.load()
            }.onFailure { failure ->
                _error.value = "Не удалось распаковать встроенный rootfs: ${failure.message}"
            }
        }
    }

    fun inspection(profile: EnvironmentProfile): InspectionReport = ImageInspector.inspect(profile, host)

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
        EnvironmentService.start(getApplication(), profile.id)
        return true
    }

    fun stop() = EnvironmentService.stop(getApplication())

    fun dismissError() {
        _error.value = null
    }
}
