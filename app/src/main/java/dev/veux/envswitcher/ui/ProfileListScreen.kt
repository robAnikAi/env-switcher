package dev.veux.envswitcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.veux.envswitcher.SetupState
import dev.veux.envswitcher.SetupStatus
import dev.veux.envswitcher.core.HostFacts
import dev.veux.envswitcher.core.InspectionReport
import dev.veux.envswitcher.core.Level
import dev.veux.envswitcher.data.EnvironmentProfile
import dev.veux.envswitcher.service.SessionState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileListScreen(
    host: HostFacts,
    profiles: List<EnvironmentProfile>,
    inspections: Map<String, InspectionReport>,
    session: SessionState,
    setup: SetupState,
    resolvedPaths: Map<String, String>,
    error: String?,
    onRetrySetup: () -> Unit,
    onDismissError: () -> Unit,
    onLaunch: (EnvironmentProfile) -> Unit,
    onEdit: (EnvironmentProfile) -> Unit,
    onAdd: () -> Unit,
    onDelete: (EnvironmentProfile) -> Unit,
    onOpenSession: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Environments") },
                actions = {
                    TextButton(onClick = onAdd) { Text("New") }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { HostCard(host) }
            item { SetupBanner(setup, onRetrySetup) }

            if (session.status != SessionState.Status.IDLE) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                        ),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Session: ${session.status}",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    session.profileName + (session.message?.let { " · $it" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            TextButton(onClick = onOpenSession) { Text("Open") }
                        }
                    }
                }
            }

            if (profiles.isEmpty()) {
                item { Text("No profiles. Tap “New”.", style = MaterialTheme.typography.bodyMedium) }
            }

            items(profiles, key = { it.id }) { profile ->
                ProfileCard(
                    profile = profile,
                    resolvedPath = resolvedPaths[profile.id] ?: profile.rootfsPath,
                    report = inspections[profile.id],
                    onLaunch = { onLaunch(profile) },
                    onEdit = { onEdit(profile) },
                    onDelete = { onDelete(profile) },
                )
            }
        }
    }

    if (error != null) {
        AlertDialog(
            onDismissRequest = onDismissError,
            confirmButton = { TextButton(onClick = onDismissError) { Text("Close") } },
            title = { Text("Not launchable") },
            text = { Text(error, style = MaterialTheme.typography.bodySmall) },
        )
    }
}

/**
 * Shows what happened to the bundled rootfs. Without this the only signal was a blocker on
 * the card, which is how a path-resolution bug stayed invisible in 0.2.0.
 */
@Composable
private fun SetupBanner(setup: SetupState, onRetry: () -> Unit) {
    val (title, colour) = when (setup.status) {
        SetupStatus.READY -> "Встроенный rootfs: готов" to MaterialTheme.colorScheme.secondary
        SetupStatus.PENDING -> "Встроенный rootfs: распаковываю…" to MaterialTheme.colorScheme.tertiary
        SetupStatus.FAILED -> "Встроенный rootfs: ошибка" to MaterialTheme.colorScheme.error
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(10.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = colour)
            if (setup.detail.isNotBlank()) {
                Text(
                    setup.detail,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (setup.status == SetupStatus.FAILED) {
                Spacer(Modifier.height(4.dp))
                OutlinedButton(onClick = onRetry) { Text("Повторить распаковку") }
            }
        }
    }
}

@Composable
private fun HostCard(host: HostFacts) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(12.dp)) {
            Text("Host", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(4.dp))
            Text(
                host.summary(),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

@Composable
private fun ProfileCard(
    profile: EnvironmentProfile,
    resolvedPath: String,
    report: InspectionReport?,
    onLaunch: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    var showDetails by remember { mutableStateOf(false) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(12.dp)) {
            Text(profile.name, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(2.dp))
            Text(
                resolvedPath,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip(profile.runtime.name)
                Chip(profile.guestFamily.name)
                Chip("${profile.width}x${profile.height}@${profile.dpi}")
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip(profile.renderer.name)
                Chip(profile.displayBridge.name)
            }

            if (report != null) {
                Spacer(Modifier.height(8.dp))
                val colour = when {
                    !report.canLaunch -> MaterialTheme.colorScheme.error
                    report.warnings.isNotEmpty() -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.secondary
                }
                Text(
                    report.headline(),
                    style = MaterialTheme.typography.bodySmall,
                    color = colour,
                )
                report.warnings.firstOrNull()?.let {
                    Text(
                        it.message,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onLaunch,
                    enabled = report?.canLaunch == true,
                ) { Text("Launch") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = onEdit) { Text("Edit") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = onDelete) { Text("Delete") }
            }

            if (report != null && !report.canLaunch) {
                TextButton(onClick = { showDetails = true }) { Text("Почему недоступно") }
            }

            if (showDetails && report != null) {
                AlertDialog(
                    onDismissRequest = { showDetails = false },
                    confirmButton = {
                        TextButton(onClick = { showDetails = false }) { Text("Понятно") }
                    },
                    title = { Text("Почему нельзя запустить") },
                    text = {
                        Column {
                            report.checks.filter { it.level != Level.OK }.forEach { check ->
                                Text(
                                    "${check.level}: ${check.message}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (check.level == Level.BLOCKER) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                                Spacer(Modifier.height(6.dp))
                            }
                            Text(
                                "Android-гость требует root (CAP_SYS_ADMIN): без него гостевой binderfs " +
                                    "не смонтировать. Rootless-режим даёт Linux-окружение, но не Android.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun Chip(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = if (text.contains("PROOT")) Color(0xFF9FD0A8) else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}
