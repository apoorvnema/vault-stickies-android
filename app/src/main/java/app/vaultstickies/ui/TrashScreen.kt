package app.vaultstickies.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import app.vaultstickies.MainViewModel
import app.vaultstickies.Screen
import app.vaultstickies.data.Note

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashScreen(vm: MainViewModel) {
    BackHandler { vm.screen = Screen.Notes }
    var confirm by remember { mutableStateOf<(() -> Unit)?>(null) }
    var confirmText by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Trash") },
                navigationIcon = { IconButton(onClick = { vm.screen = Screen.Notes }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    if (vm.trash.isNotEmpty()) TextButton(onClick = {
                        confirmText = "Delete all notes in the trash forever?"
                        confirm = { vm.emptyTrash() }
                    }) { Text("Empty trash") }
                },
            )
        },
    ) { pad ->
        LazyVerticalStaggeredGrid(
            columns = StaggeredGridCells.Adaptive(160.dp),
            contentPadding = PaddingValues(10.dp),
            verticalItemSpacing = 8.dp,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize().padding(pad),
        ) {
            item(span = StaggeredGridItemSpan.FullLine) {
                Text(
                    "Notes in the trash are deleted after 30 days.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(6.dp),
                )
            }
            items(vm.trash, key = { it.id }) { n -> TrashCard(n, vm) { t, a -> confirmText = t; confirm = a } }
        }
    }

    confirm?.let { action ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            text = { Text(confirmText) },
            confirmButton = { TextButton(onClick = { action(); confirm = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun TrashCard(n: Note, vm: MainViewModel, ask: (String, () -> Unit) -> Unit) {
    Column {
        NoteCard(n, onOpen = {}, onToggle = { _, _ -> }, modifier = Modifier.fillMaxWidth())
        Row {
            IconButton(onClick = { vm.restore(n.id) }) { Icon(Icons.Filled.RestoreFromTrash, "Restore") }
            IconButton(onClick = { ask("Delete \"${n.title}\" forever?") { vm.deleteForever(n.id) } }) {
                Icon(Icons.Filled.DeleteForever, "Delete forever")
            }
        }
    }
}
