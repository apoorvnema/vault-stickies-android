package app.vaultstickies.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import app.vaultstickies.MainViewModel
import app.vaultstickies.sync.CloudSettings

/** "Pair with LAPTOP-7?" after scanning the desktop app's QR code. */
@Composable
fun PairDialog(vm: MainViewModel) {
    val p = vm.pairRequest ?: return
    val ctx = LocalContext.current
    val s = CloudSettings.load(ctx)
    val replaces = when {
        !s.enabled -> null
        s.backend == "peer" && s.peerFingerprint == p.fingerprint -> null
        s.backend == "peer" -> "This replaces the pairing with ${s.peerName.ifEmpty { "another computer" }}."
        else -> "Your ${if (s.backend == "s3") "S3" else "WebDAV"} server stays: this phone syncs with the computer on the same Wi-Fi, " +
            "and with the server when you're away."
    }
    AlertDialog(
        onDismissRequest = { vm.pairRequest = null },
        title = { Text("Sync with ${p.name}?") },
        text = {
            Text(
                listOfNotNull(
                    "Notes sync directly with this computer whenever both are on the same network, with no server in between. " +
                        "Changes made on either side show up on the other within seconds.",
                    replaces,
                ).joinToString("\n\n"),
            )
        },
        confirmButton = { TextButton(onClick = { vm.confirmPair() }) { Text("Pair") } },
        dismissButton = { TextButton(onClick = { vm.pairRequest = null }) { Text("Cancel") } },
    )
}
