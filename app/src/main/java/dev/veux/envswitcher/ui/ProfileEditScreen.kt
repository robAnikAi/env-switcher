package dev.veux.envswitcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.veux.envswitcher.data.DisplayBridge
import dev.veux.envswitcher.data.EnvironmentProfile
import dev.veux.envswitcher.data.GuestFamily
import dev.veux.envswitcher.data.Renderer
import dev.veux.envswitcher.data.RuntimeKind

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileEditScreen(
    initial: EnvironmentProfile?,
    onSave: (EnvironmentProfile) -> Unit,
    onCancel: () -> Unit,
) {
    val base = initial ?: EnvironmentProfile(name = "", rootfsPath = "")
    var name by remember { mutableStateOf(base.name) }
    var rootfs by remember { mutableStateOf(base.rootfsPath) }
    var family by remember { mutableStateOf(base.guestFamily) }
    var runtime by remember { mutableStateOf(base.runtime) }
    var renderer by remember { mutableStateOf(base.renderer) }
    var bridge by remember { mutableStateOf(base.displayBridge) }
    var width by remember { mutableStateOf(base.width.toString()) }
    var height by remember { mutableStateOf(base.height.toString()) }
    var dpi by remember { mutableStateOf(base.dpi.toString()) }
    var binds by remember { mutableStateOf(base.binds.joinToString(",")) }
    var command by remember { mutableStateOf(base.command) }
    var notes by remember { mutableStateOf(base.notes) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (initial == null) "New environment" else "Edit environment") },
                actions = { TextButton(onClick = onCancel) { Text("Cancel") } },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = rootfs,
                onValueChange = { rootfs = it },
                label = { Text("rootfs path (\${FILES} allowed)") },
                modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodySmall,
            )

            Text("Guest family", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GuestFamily.values().forEach { value ->
                    FilterChip(
                        selected = family == value,
                        onClick = { family = value },
                        label = { Text(value.name, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }

            Text("Isolation runtime", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RuntimeKind.values().forEach { value ->
                    FilterChip(
                        selected = runtime == value,
                        onClick = { runtime = value },
                        label = { Text(value.name, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }

            Text("Renderer", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Renderer.values().forEach { value ->
                    FilterChip(
                        selected = renderer == value,
                        onClick = { renderer = value },
                        label = { Text(value.name, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }

            Text("Display bridge", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DisplayBridge.values().forEach { value ->
                    FilterChip(
                        selected = bridge == value,
                        onClick = { bridge = value },
                        label = { Text(value.name, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = width,
                    onValueChange = { width = it.filter(Char::isDigit) },
                    label = { Text("Width") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = height,
                    onValueChange = { height = it.filter(Char::isDigit) },
                    label = { Text("Height") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = dpi,
                    onValueChange = { dpi = it.filter(Char::isDigit) },
                    label = { Text("DPI") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }

            OutlinedTextField(
                value = binds,
                onValueChange = { binds = it },
                label = { Text("Extra binds (comma separated host[:guest])") },
                modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                value = command,
                onValueChange = { command = it },
                label = { Text("Guest command (пусто = интерактивный shell)") },
                modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                value = notes,
                onValueChange = { notes = it },
                label = { Text("Notes") },
                modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodySmall,
            )

            Button(
                onClick = {
                    onSave(
                        base.copy(
                            name = name,
                            rootfsPath = rootfs,
                            guestFamily = family,
                            runtime = runtime,
                            renderer = renderer,
                            displayBridge = bridge,
                            width = width.toIntOrNull() ?: base.width,
                            height = height.toIntOrNull() ?: base.height,
                            dpi = dpi.toIntOrNull() ?: base.dpi,
                            binds = binds.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                            command = command,
                            notes = notes,
                        ),
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Save") }
            Spacer(Modifier.height(24.dp))
        }
    }
}
