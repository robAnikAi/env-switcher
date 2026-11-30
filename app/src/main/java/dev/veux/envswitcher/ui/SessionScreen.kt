package dev.veux.envswitcher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.veux.envswitcher.service.SessionBus
import dev.veux.envswitcher.service.SessionState

/**
 * Session screen = the "guest window" plus the exit path back to the manager.
 *
 * Exit is deliberately over-specified: system back gesture (BackHandler), the
 * toolbar "Back" action and the explicit stop button all funnel into the same
 * stop + finish pair, so there is no state in which the user is stuck inside a
 * guest that they cannot leave.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionScreen(
    state: SessionState,
    log: List<String>,
    onStop: () -> Unit,
    onBackToList: () -> Unit,
) {
    val running = state.status == SessionState.Status.RUNNING ||
        state.status == SessionState.Status.PREPARING ||
        state.status == SessionState.Status.STOPPING

    BackHandler {
        if (running) onStop()
        onBackToList()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(state.profileName.ifBlank { "Session" }, style = MaterialTheme.typography.titleMedium)
                },
                navigationIcon = {
                    TextButton(onClick = {
                        if (running) onStop()
                        onBackToList()
                    }) { Text("← Manager") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text(
                        "${state.status} · ${state.runtimeLabel.ifBlank { "-" }}" +
                            (state.exitCode?.let { " · exit $it" } ?: ""),
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }

            Box(
                Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .background(Color.Black),
            ) {
                // Attachment point for the guest compositor (see GuestSurface kdoc).
                GuestSurface(Modifier.fillMaxSize())
                Text(
                    "display bridge: LOG_ONLY (no guest compositor wired in MVP)",
                    color = Color(0xFF66BB6A),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(6.dp),
                )
            }

            val listState = rememberLazyListState()
            LaunchedEffect(log.size) {
                if (log.isNotEmpty()) listState.scrollToItem(log.size - 1)
            }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color(0xFF07090B)),
            ) {
                items(log) { line ->
                    Text(
                        line,
                        color = if (line.startsWith("[error]")) Color(0xFFFF8A80) else Color(0xFFB9F6CA),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 1.dp),
                    )
                }
            }

            if (running) {
                var draft by remember { mutableStateOf("") }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("команда в госте, напр. ls /", fontSize = 12.sp) },
                        singleLine = true,
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = {
                        if (draft.isNotBlank()) {
                            SessionBus.log("\$ " + draft)
                            SessionBus.sendInput(draft)
                            draft = ""
                        }
                    }) { Text("Run") }
                }
                Spacer(Modifier.height(8.dp))
            }

            Button(
                onClick = {
                    onStop()
                    onBackToList()
                },
                modifier = Modifier.fillMaxWidth().padding(12.dp),
            ) { Text("Stop environment and return to manager") }
        }
    }
}
