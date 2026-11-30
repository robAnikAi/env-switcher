package dev.veux.envswitcher.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class SessionState(
    val status: Status = Status.IDLE,
    val profileId: String? = null,
    val profileName: String = "",
    val runtimeLabel: String = "",
    val startedAt: Long = 0L,
    val exitCode: Int? = null,
    val message: String? = null,
) {
    enum class Status { IDLE, PREPARING, RUNNING, STOPPING, EXITED, FAILED }
}

/**
 * Single source of truth between the foreground service (writer, off the main thread)
 * and Compose (reader). Keeping it out of the service binder removes the
 * bindService/disconnect state machine, which is the part that usually rots.
 */
object SessionBus {

    private const val MAX_LINES = 600

    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    fun update(block: (SessionState) -> SessionState) = _state.update(block)

    @Volatile
    private var inputSink: ((String) -> Boolean)? = null

    /** Bound by the service while a guest process is alive; unbound on exit. */
    fun bindInput(sink: ((String) -> Boolean)?) {
        inputSink = sink
    }

    /** Sends one line to the guest's stdin. False when no session is attached. */
    fun sendInput(line: String): Boolean = inputSink?.invoke(line) ?: false

    fun log(line: String) {
        if (line.isEmpty()) return
        _log.update { current ->
            val next = if (current.size >= MAX_LINES) current.drop(current.size - MAX_LINES + 1) else current
            next + line
        }
    }

    fun reset() {
        _log.value = emptyList()
        _state.value = SessionState()
    }
}
