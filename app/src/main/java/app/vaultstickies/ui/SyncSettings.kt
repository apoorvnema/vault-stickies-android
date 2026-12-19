package app.vaultstickies.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.vaultstickies.sync.CloudSettings
import app.vaultstickies.sync.CloudSync
import app.vaultstickies.sync.Secrets
import app.vaultstickies.sync.text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.vault_stickies_ffi.PairInfo
import uniffi.vault_stickies_ffi.SyncException
import uniffi.vault_stickies_ffi.importRemotelySyncLink
import uniffi.vault_stickies_ffi.testConnection

/**
 * Settings → Sync: the app's own sync with a WebDAV or S3 server, in the
 * same format as Obsidian's Remotely Sync plugin, so both can share a server.
 */
@Composable
fun SyncSettings(onSaved: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var form by remember { mutableStateOf(CloudSettings.load(ctx)) }
    // Typed passwords; an empty one keeps the saved password unless "Clear" was tapped.
    val typed = remember { mutableStateMapOf<String, String>() }
    val cleared = remember { mutableStateMapOf<String, Boolean>() }
    var link by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun secret(name: String): String = typed[name].orEmpty().ifEmpty { if (cleared[name] == true) "" else Secrets.get(ctx, name) }

    Text("Sync", style = MaterialTheme.typography.labelLarge)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Sync with a server", style = MaterialTheme.typography.bodyMedium)
            Text(
                "WebDAV (Nextcloud, Koofr…) or S3. Works without Obsidian, and alongside its Remotely Save or Remotely Sync plugin.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = form.enabled, onCheckedChange = { form = form.copy(enabled = it) })
    }
    if (!form.enabled) {
        SaveRow(busy = busy, onSave = { save(ctx, form, typed, cleared); message = "Sync is off."; onSaved() }, onTest = null)
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        return
    }

    // The plugin's export links fill the form. Remotely Save exports in parts
    // (Basic And Advanced, then the service's part): each fills in what it has.
    if (link == null) {
        TextButton(onClick = { link = "" }) { Text("Paste a Remotely Save or Sync settings link") }
    } else {
        OutlinedTextField(
            value = link.orEmpty(), onValueChange = { link = it },
            label = { Text("obsidian://remotely-save?func=settings…") },
            modifier = Modifier.fillMaxWidth(), minLines = 2,
        )
        Row {
            Button(onClick = {
                runCatching { importRemotelySyncLink(link.orEmpty().trim()) }
                    .onSuccess { i ->
                        val r = i.remote
                        if (r.backend.isNotEmpty()) form = form.copy(backend = r.backend)
                        if (i.connection && r.backend == "webdav") {
                            form = form.copy(webdavUrl = r.webdavUrl, webdavUser = r.webdavUser, remoteDir = r.webdavDir)
                            typed[Secrets.WEBDAV] = r.webdavPassword
                        } else if (i.connection) {
                            form = form.copy(s3Endpoint = r.s3Endpoint, s3Region = r.s3Region, s3Bucket = r.s3Bucket, s3KeyId = r.s3KeyId, s3PathStyle = r.s3PathStyle)
                            typed[Secrets.S3] = r.s3Secret
                        }
                        i.e2eMethod?.let { form = form.copy(e2eMethod = it) }
                        i.e2ePassword?.let { pw ->
                            typed[Secrets.E2E] = pw
                            if (pw.isEmpty()) cleared[Secrets.E2E] = true else cleared.remove(Secrets.E2E)
                        }
                        link = null
                        val done = if (i.warnings.isEmpty()) "Test, then Save." else ""
                        message = (listOf("Settings from \"${i.vault}\" filled in. $done".trim()) + i.warnings).joinToString("\n")
                    }
                    .onFailure { message = (it as? SyncException)?.text ?: it.message }
            }) { Text("Use link") }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = { link = null }) { Text("Cancel") }
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = form.backend == "webdav", onClick = { form = form.copy(backend = "webdav") }, label = { Text("WebDAV") })
        FilterChip(selected = form.backend == "s3", onClick = { form = form.copy(backend = "s3") }, label = { Text("S3") })
        FilterChip(selected = form.backend == "peer", onClick = { form = form.copy(backend = "peer") }, label = { Text("My computer") })
    }
    if (form.backend == "peer") {
        PeerSection(form, onPair = { p ->
            CloudSync.pair(ctx, p, form, peerOnly = true)
            form = CloudSettings.load(ctx)
            message = "Paired with ${p.name}. Syncing…"
        }, onUnpair = {
            form = CloudSync.unpair(ctx, form)
            message = "Unpaired. Sync is off."
            onSaved()
        })
    } else if (form.backend == "s3") {
        Field("Endpoint", form.s3Endpoint, "https://s3.us-east-1.amazonaws.com", KeyboardType.Uri) { form = form.copy(s3Endpoint = it) }
        Field("Region", form.s3Region, "us-east-1") { form = form.copy(s3Region = it) }
        Field("Bucket", form.s3Bucket) { form = form.copy(s3Bucket = it) }
        Field("Access key ID", form.s3KeyId) { form = form.copy(s3KeyId = it) }
        SecretField(ctx, "Secret access key", Secrets.S3, typed, cleared)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = form.s3PathStyle, onCheckedChange = { form = form.copy(s3PathStyle = it) })
            Text("Path-style URLs (MinIO and most self-hosted)", style = MaterialTheme.typography.bodySmall)
        }
    } else {
        Field("Server address", form.webdavUrl, "https://cloud.example.com/remote.php/dav/files/me/", KeyboardType.Uri) { form = form.copy(webdavUrl = it) }
        Field("Username", form.webdavUser) { form = form.copy(webdavUser = it) }
        SecretField(ctx, "Password", Secrets.WEBDAV, typed, cleared)
    }
    if (form.backend != "peer") {
        SecretField(ctx, "Encryption password (the plugin's, if set)", Secrets.E2E, typed, cleared)
        Text("Encryption method (the plugin's \"Encryption Method\")", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val rclone = form.e2eMethod == "rclone-base64"
            FilterChip(selected = rclone, onClick = { form = form.copy(e2eMethod = "rclone-base64") }, label = { Text("RClone (Remotely Save)") })
            FilterChip(selected = !rclone, onClick = { form = form.copy(e2eMethod = "openssl-base64") }, label = { Text("OpenSSL (Remotely Sync)") })
        }
        // The computer at home, this server when away.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Use my computer when nearby", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "On the same Wi-Fi as your computer, sync straight with it: instant, and no internet needed. " +
                        "Away from it, use this server.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = form.peerNearby, onCheckedChange = { form = form.copy(peerNearby = it) })
        }
        if (form.peerNearby) {
            PeerSection(form, onPair = { p ->
                // Keep what was typed in the form, then add the computer.
                save(ctx, form, typed, cleared)
                typed.clear(); cleared.clear()
                CloudSync.pair(ctx, p, CloudSettings.load(ctx), peerOnly = false)
                form = CloudSettings.load(ctx)
                message = "Paired with ${p.name}. It's used whenever you're on the same Wi-Fi."
                onSaved()
            }, onUnpair = {
                form = CloudSync.unpair(ctx, form)
                message = "Unpaired. This phone syncs with the server only."
                onSaved()
            })
        }
    }

    var more by remember { mutableStateOf(false) }
    TextButton(onClick = { more = !more }) { Text(if (more) "Fewer options" else "More options") }
    if (more) {
        val job = remember(form) { runCatching { CloudSync.job(ctx, form, secrets = { "" }) }.getOrNull() }
        if (form.backend != "peer") {
            Field("Folder on the server", form.remoteDir, job?.remote?.webdavDir ?: "") { form = form.copy(remoteDir = it) }
            Field("Notes folder in the vault", form.vaultPath, job?.opts?.vaultPath ?: "") { form = form.copy(vaultPath = it) }
        }
        Field("This device's name", form.device, CloudSettings.defaultDevice()) { form = form.copy(device = it) }
        Text(
            "The server folder is Remotely Sync's base folder (the vault's name unless you changed it there). " +
                "The device name labels conflict copies.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    SaveRow(
        busy = busy,
        onTest = {
            busy = true; message = null
            scope.launch {
                message = withContext(Dispatchers.IO) {
                    runCatching {
                        val j = CloudSync.job(ctx, form, ::secret)
                        testConnection(j.remote, j.opts)
                    }.fold({ it }, { (it as? SyncException)?.text ?: it.message ?: "Failed" })
                }
                busy = false
            }
        },
        onSave = {
            save(ctx, form, typed, cleared)
            typed.clear(); cleared.clear()
            message = "Saved. Syncing…"
            onSaved()
        },
    )
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
}

private fun save(ctx: Context, form: CloudSettings, typed: Map<String, String>, cleared: Map<String, Boolean>) {
    for (name in listOf(Secrets.WEBDAV, Secrets.S3, Secrets.E2E)) {
        val t = typed[name].orEmpty()
        if (t.isNotEmpty()) Secrets.set(ctx, name, t) else if (cleared[name] == true) Secrets.set(ctx, name, "")
    }
    form.save(ctx)
    CloudSync.settingsChanged(ctx)
}

@Composable
private fun SaveRow(busy: Boolean, onTest: (() -> Unit)?, onSave: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (onTest != null) {
            OutlinedButton(onClick = onTest, enabled = !busy) { Text("Test") }
            Spacer(Modifier.width(8.dp))
        }
        Button(onClick = onSave, enabled = !busy) { Text("Save") }
        if (busy) { Spacer(Modifier.width(12.dp)); CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
    }
}

@Composable
private fun Field(label: String, value: String, hint: String = "", type: KeyboardType = KeyboardType.Text, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) },
        placeholder = if (hint.isNotEmpty()) ({ Text(hint) }) else null,
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = type),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun SecretField(ctx: Context, label: String, name: String, typed: MutableMap<String, String>, cleared: MutableMap<String, Boolean>) {
    val saved = Secrets.has(ctx, name) && cleared[name] != true
    OutlinedTextField(
        value = typed[name].orEmpty(), onValueChange = { typed[name] = it },
        label = { Text(label) },
        placeholder = if (saved) ({ Text("Saved (leave empty to keep)") }) else null,
        singleLine = true, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = if (saved) ({ TextButton(onClick = { cleared[name] = true; typed[name] = "" }) { Text("Clear") } }) else null,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Settings → Sync → My computer: pair with the desktop app on the same network. */
@Composable
private fun PeerSection(form: CloudSettings, onPair: (PairInfo) -> Unit, onUnpair: () -> Unit) {
    var link by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    if (form.paired) {
        Text("Paired with ${form.peerName.ifEmpty { "your computer" }}", style = MaterialTheme.typography.bodyMedium)
        Text(
            (if (form.backend == "peer") "Syncs whenever this phone and the computer are on the same network and Vault Stickies runs there. "
            else "Used whenever this phone and the computer are on the same Wi-Fi and Vault Stickies runs there. ") +
                "Last address: ${form.peerAddrs.firstOrNull().orEmpty()}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onUnpair) { Text("Unpair") }
    } else {
        Text(
            "On the computer, open Vault Stickies → Settings → Phones, turn it on and click Pair a phone. " +
                "Then point this phone's camera at the QR code and tap the link.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    OutlinedTextField(
        value = link, onValueChange = { link = it; error = null },
        label = { Text(if (form.paired) "Pair again: paste a link" else "Or paste the link (Copy link on the computer)") },
        placeholder = { Text("vaultstickies://pair?…") },
        modifier = Modifier.fillMaxWidth(), singleLine = true,
    )
    if (link.isNotBlank()) {
        Button(onClick = {
            runCatching { uniffi.vault_stickies_ffi.parsePairLink(link.trim()) }
                .onSuccess { p ->
                    link = ""
                    onPair(p)
                }
                .onFailure { error = (it as? SyncException)?.text ?: it.message }
        }) { Text("Pair") }
    }
    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
}
