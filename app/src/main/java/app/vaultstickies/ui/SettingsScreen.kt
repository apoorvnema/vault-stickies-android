package app.vaultstickies.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.vaultstickies.BuildConfig
import app.vaultstickies.MainViewModel
import app.vaultstickies.Screen
import app.vaultstickies.update.Updater

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel) {
    BackHandler { vm.screen = Screen.Notes }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = { vm.screen = Screen.Notes }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Notes in", style = MaterialTheme.typography.labelLarge)
            Text(vm.folderLabel.ifEmpty { "Not chosen" }, style = MaterialTheme.typography.bodyMedium)
            HorizontalDivider()
            SyncSettings(onSaved = { vm.loadSync() })
            HorizontalDivider()
            Text("Updates", style = MaterialTheme.typography.labelLarge)
            Text("Vault Stickies ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { vm.checkForUpdates() }, enabled = !vm.checkingUpdate && vm.updateProgress == null) { Text("Check for updates") }
                if (vm.checkingUpdate) { Spacer(Modifier.width(12.dp)); CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
            }
            vm.updateMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            vm.update?.let { r ->
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Version ${r.version} is available", style = MaterialTheme.typography.titleSmall)
                        if (r.notes.isNotEmpty()) Text(r.notes, style = MaterialTheme.typography.bodySmall)
                        UpdateAction(vm)
                    }
                }
            }
        }
    }
    InstallPermissionDialog(vm)
}

/** "Update" button, or the download's progress. */
@Composable
fun UpdateAction(vm: MainViewModel) {
    val p = vm.updateProgress
    if (p != null) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Downloading… ${(p * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
        }
    } else {
        Button(onClick = { vm.installUpdate() }) { Text("Update") }
    }
}

/** Android asks once to allow installs from this app; explain and open that setting. */
@Composable
fun InstallPermissionDialog(vm: MainViewModel) {
    if (!vm.needsInstallPermission) return
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = { vm.needsInstallPermission = false },
        title = { Text("Allow updates") },
        text = { Text("To install updates, turn on \"Allow from this source\" for Vault Stickies, then come back and tap Update again.") },
        confirmButton = {
            TextButton(onClick = {
                vm.needsInstallPermission = false
                runCatching { ctx.startActivity(Updater.installSettings(ctx)) }
            }) { Text("Open settings") }
        },
        dismissButton = { TextButton(onClick = { vm.needsInstallPermission = false }) { Text("Not now") } },
    )
}
