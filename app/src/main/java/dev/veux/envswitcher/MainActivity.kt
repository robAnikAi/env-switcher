package dev.veux.envswitcher

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.veux.envswitcher.data.EnvironmentProfile
import dev.veux.envswitcher.ui.EnvSwitcherTheme
import dev.veux.envswitcher.ui.ProfileEditScreen
import dev.veux.envswitcher.ui.ProfileListScreen
import dev.veux.envswitcher.ui.SessionScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            EnvSwitcherTheme {
                AppRoot()
            }
        }
    }
}

private enum class Screen { LIST, EDIT, SESSION }

@Composable
private fun AppRoot(vm: ManagerViewModel = viewModel()) {
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val log by vm.log.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val rootfsRevision by vm.rootfsRevision.collectAsStateWithLifecycle()
    val setup by vm.setup.collectAsStateWithLifecycle()

    var screen by remember { mutableStateOf(Screen.LIST) }
    var editing by remember { mutableStateOf<EnvironmentProfile?>(null) }

    val inspections = remember(profiles, rootfsRevision) { profiles.associate { it.id to vm.inspection(it) } }
    val resolvedPaths = remember(profiles) { profiles.associate { it.id to vm.resolvePath(it.rootfsPath) } }

    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    when (screen) {
        Screen.LIST -> ProfileListScreen(
            host = vm.host,
            profiles = profiles,
            inspections = inspections,
            session = session,
            setup = setup,
            resolvedPaths = resolvedPaths,
            error = error,
            onRetrySetup = vm::provisionBundledRootfs,
            onDismissError = vm::dismissError,
            onLaunch = { profile ->
                if (vm.launch(profile)) screen = Screen.SESSION
            },
            onEdit = { profile ->
                editing = profile
                screen = Screen.EDIT
            },
            onAdd = {
                editing = null
                screen = Screen.EDIT
            },
            onDelete = { vm.delete(it.id) },
            onOpenSession = { screen = Screen.SESSION },
        )

        Screen.EDIT -> ProfileEditScreen(
            initial = editing,
            onSave = { profile ->
                vm.save(profile)
                screen = Screen.LIST
            },
            onCancel = { screen = Screen.LIST },
        )

        Screen.SESSION -> SessionScreen(
            state = session,
            log = log,
            onStop = vm::stop,
            onBackToList = { screen = Screen.LIST },
        )
    }
}
