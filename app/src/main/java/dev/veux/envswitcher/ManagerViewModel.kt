package dev.veux.envswitcher

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import dev.veux.envswitcher.core.HostFacts
import dev.veux.envswitcher.core.ImageInspector
import dev.veux.envswitcher.core.InspectionReport
import dev.veux.envswitcher.data.EnvironmentProfile
import dev.veux.envswitcher.data.ProfileRepository
import dev.veux.envswitcher.service.EnvironmentService
import dev.veux.envswitcher.service.SessionBus
import dev.veux.envswitcher.service.SessionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class ManagerViewModel(application: Application) : AndroidViewModel(application) {

    private val repo = ProfileRepository(application)

    val host: HostFacts = HostFacts.probe()

    private val _profiles = MutableStateFlow(repo.ensureSeeded())
    val profiles: StateFlow<List<EnvironmentProfile>> = _profiles.asStateFlow()

    val session: StateFlow<SessionState> = SessionBus.state
    val log: StateFlow<List<String>> = SessionBus.log

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    fun inspection(profile: EnvironmentProfile): InspectionReport = ImageInspector.inspect(profile, host)

    fun save(profile: EnvironmentProfile) {
        _profiles.value = repo.upsert(profile.copy(
            rootfsPath = profile.rootfsPath.trim(),
            name = profile.name.trim().ifBlank { "unnamed" },
        ))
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
