import SwiftUI

/// Settings: sync (a WebDAV or S3 server, or the computer), and where the notes are.
struct SettingsView: View {
    @EnvironmentObject var store: NoteStore
    @EnvironmentObject var sync: SyncService
    @EnvironmentObject var router: AppRouter
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                SyncSettingsSection()
                Section {
                    LabeledContent("Notes in", value: store.folderLabel)
                    Button { router.pickFolder() } label: { Label(store.usesAppStorage ? "Pick a folder" : "Pick another folder", systemImage: "folder") }
                    if !store.usesAppStorage {
                        Button { store.useAppStorage() } label: { Label("Use app storage", systemImage: "iphone") }
                    }
                    Text("\(store.notes.count) notes, \(store.trash.count) in the trash").font(.footnote).foregroundStyle(.secondary)
                } header: { Text("Notes") } footer: {
                    Text(store.usesAppStorage
                         ? "Markdown files in Files › On My iPhone › Stickies › Sticky. Pick a folder to keep them in your Obsidian vault instead (picking the vault uses its Sticky folder)."
                         : "Markdown files in the folder you picked, shared with Obsidian and its sync. App storage is the app's own folder.")
                }
                if !sync.settings.enabled, let o = sync.obsidian {
                    Section {
                        LabeledContent("Obsidian", value: o.text(now: nowMs(), asked: sync.obsidianAsked))
                        if let v = o.vault { LabeledContent("Vault", value: v) }
                    } header: { Text("Sync through Obsidian") } footer: {
                        Text("The Vault Stickies Bridge plugin reports Remotely Save's syncs here. Tap the sync status on the board, or pull down, to sync through Obsidian.")
                    }
                }
                Section("About") {
                    LabeledContent("Version", value: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "")
                    Link("Vault Stickies on GitHub", destination: URL(string: "https://github.com/apoorvnema/vault-stickies-android")!)
                }
            }
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() } } }
        }
    }
}

/// Settings › Sync, the same choices as on Android.
struct SyncSettingsSection: View {
    @EnvironmentObject var sync: SyncService
    @State private var form = SyncSettings.load()
    /// Passwords typed in the form; an empty one keeps the saved secret, unless cleared.
    @State private var typed: [String: String] = [:]
    @State private var cleared: Set<String> = []
    @State private var link: String?
    @State private var pairLink = ""
    @State private var message: String?
    @State private var busy = false
    @State private var more = false

    private func secret(_ name: String) -> String {
        if let t = typed[name], !t.isEmpty { return t }
        return cleared.contains(name) ? "" : Keychain.get(name)
    }

    var body: some View {
        Section {
            Toggle(isOn: $form.enabled) {
                VStack(alignment: .leading) {
                    Text("Sync")
                    Text("With a WebDAV or S3 server (works alongside Obsidian's Remotely Save or Remotely Sync), or straight with your computer.")
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
            if form.enabled {
                Picker("Sync with", selection: $form.backend) {
                    Text("WebDAV").tag("webdav")
                    Text("S3").tag("s3")
                    Text("My computer").tag("peer")
                }
                .pickerStyle(.segmented)
            }
        } header: { Text("Sync") } footer: {
            if let m = sync.status.message, form == sync.settings { Text(statusLine + " " + m) } else if form == sync.settings, sync.settings.enabled { Text(statusLine) }
        }

        if form.enabled {
            if form.backend == "peer" {
                peerSection(peerOnly: true)
            } else {
                serverSection
                Section {
                    Toggle(isOn: $form.peerNearby) {
                        VStack(alignment: .leading) {
                            Text("Use my computer when nearby")
                            Text("On the same Wi-Fi as your computer, sync straight with it: instant, and no internet needed. Away from it, use this server.")
                                .font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
                if form.peerNearby { peerSection(peerOnly: false) }
            }
            Section {
                DisclosureGroup("More options", isExpanded: $more) {
                    if form.backend != "peer" {
                        field("Folder on the server", $form.remoteDir, SyncSettings.standaloneVault)
                        field("Notes folder in the vault", $form.vaultPath, SyncSettings.standalonePath)
                    }
                    field("This device's name", $form.device, SyncSettings.defaultDevice())
                    Text("The server folder is Remotely Sync's base folder (the vault's name unless you changed it there). The device name labels conflict copies.")
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
        }

        Section {
            HStack {
                if form.enabled {
                    Button("Test") { test() }.buttonStyle(.bordered).disabled(busy)
                }
                Button("Save") { save() }.buttonStyle(.borderedProminent).disabled(busy)
                if busy { ProgressView().padding(.leading, 8) }
            }
            if let message { Text(message).font(.footnote) }
        }
        .onAppear { form = sync.settings }
    }

    private var statusLine: String {
        if sync.status.syncing { return "Syncing…" }
        if let e = sync.status.lastError { return "Failed \(e.formatted(.relative(presentation: .named)))." }
        if let ok = sync.status.lastOk { return "Synced \(ok.formatted(.relative(presentation: .named)))." }
        return ""
    }

    @ViewBuilder private var serverSection: some View {
        Section {
            if link == nil {
                Button("Paste a Remotely Save or Sync settings link") { link = UIPasteboard.general.string ?? "" }
            } else {
                TextField("obsidian://remotely-save?func=settings…", text: Binding(get: { link ?? "" }, set: { link = $0 }), axis: .vertical)
                    .lineLimit(2...5).textInputAutocapitalization(.never).autocorrectionDisabled()
                HStack {
                    Button("Use link") { useLink() }.buttonStyle(.borderedProminent)
                    Button("Cancel") { link = nil }
                }
            }
        }
        Section(form.backend == "s3" ? "S3" : "WebDAV") {
            if form.backend == "s3" {
                field("Endpoint", $form.s3Endpoint, "https://s3.us-east-1.amazonaws.com", url: true)
                field("Region", $form.s3Region, "us-east-1")
                field("Bucket", $form.s3Bucket)
                field("Access key ID", $form.s3KeyId)
                secretField("Secret access key", Keychain.s3)
                Toggle("Path-style URLs (MinIO and most self-hosted)", isOn: $form.s3PathStyle).font(.footnote)
            } else {
                field("Server address", $form.webdavUrl, "https://cloud.example.com/remote.php/dav/files/me/", url: true)
                field("Username", $form.webdavUser)
                secretField("Password", Keychain.webdav)
            }
        }
        Section {
            secretField("Encryption password (the plugin's, if set)", Keychain.e2e)
            Picker("Encryption method", selection: Binding(get: { form.e2eMethod == "rclone-base64" ? "rclone-base64" : "openssl-base64" }, set: { form.e2eMethod = $0 })) {
                Text("RClone (Remotely Save)").tag("rclone-base64")
                Text("OpenSSL (Remotely Sync)").tag("openssl-base64")
            }
        } footer: { Text("The plugin's \"Encryption Method\".") }
    }

    @ViewBuilder private func peerSection(peerOnly: Bool) -> some View {
        Section("My computer") {
            if form.paired {
                Text("Paired with \(form.peerName.isEmpty ? "your computer" : form.peerName)")
                Text((peerOnly ? "Syncs whenever this phone and the computer are on the same network and Vault Stickies runs there. "
                      : "Used whenever this phone and the computer are on the same Wi-Fi and Vault Stickies runs there. ")
                     + "Last address: \(form.peerAddrs.first ?? "")")
                    .font(.caption).foregroundStyle(.secondary)
                Button("Unpair", role: .destructive) {
                    sync.unpair()
                    form = sync.settings
                    message = peerOnly ? "Unpaired. Sync is off." : "Unpaired. This phone syncs with the server only."
                }
            } else {
                Text("On the computer, open Vault Stickies › Settings › Phones, turn it on and click Pair a phone. Then point this phone's Camera at the QR code and tap the link.")
                    .font(.caption).foregroundStyle(.secondary)
            }
            TextField(form.paired ? "Pair again: paste a link" : "Or paste the link (Copy link on the computer)", text: $pairLink)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
            if !pairLink.trimmingCharacters(in: .whitespaces).isEmpty {
                Button("Pair") { pair(peerOnly: peerOnly) }
            }
        }
    }

    private func field(_ label: String, _ value: Binding<String>, _ hint: String = "", url: Bool = false) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label).font(.caption).foregroundStyle(.secondary)
            TextField(hint.isEmpty ? label : hint, text: value)
                .keyboardType(url ? .URL : .default)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
        }
    }

    private func secretField(_ label: String, _ name: String) -> some View {
        let saved = Keychain.has(name) && !cleared.contains(name)
        return VStack(alignment: .leading, spacing: 2) {
            Text(label).font(.caption).foregroundStyle(.secondary)
            HStack {
                SecureField(saved ? "Saved (leave empty to keep)" : label, text: Binding(get: { typed[name] ?? "" }, set: { typed[name] = $0 }))
                if saved { Button("Clear") { cleared.insert(name); typed[name] = "" }.buttonStyle(.borderless) }
            }
        }
    }

    private func storeSecrets() {
        for name in [Keychain.webdav, Keychain.s3, Keychain.e2e] {
            if let t = typed[name], !t.isEmpty { Keychain.set(name, t) } else if cleared.contains(name) { Keychain.set(name, "") }
        }
        typed = [:]
        cleared = []
    }

    private func save() {
        storeSecrets()
        sync.update(form)
        message = form.enabled ? "Saved. Syncing…" : "Sync is off."
    }

    private func test() {
        busy = true
        message = nil
        let j = sync.job(form, secret: secret)
        Task {
            let r: String = await Task.detached {
                do { return try testConnection(remote: j.remote, opts: j.opts) } catch let e as SyncException { return e.text } catch { return error.localizedDescription }
            }.value
            message = r
            busy = false
        }
    }

    private func useLink() {
        do {
            let i = try importRemotelySyncLink(link: (link ?? "").trimmingCharacters(in: .whitespacesAndNewlines))
            let r = i.remote
            if !r.backend.isEmpty { form.backend = r.backend }
            if i.connection && r.backend == "webdav" {
                form.webdavUrl = r.webdavUrl; form.webdavUser = r.webdavUser; form.remoteDir = r.webdavDir
                typed[Keychain.webdav] = r.webdavPassword
            } else if i.connection {
                form.s3Endpoint = r.s3Endpoint; form.s3Region = r.s3Region; form.s3Bucket = r.s3Bucket
                form.s3KeyId = r.s3KeyId; form.s3PathStyle = r.s3PathStyle
                typed[Keychain.s3] = r.s3Secret
            }
            if let m = i.e2eMethod { form.e2eMethod = m }
            if let pw = i.e2ePassword {
                typed[Keychain.e2e] = pw
                if pw.isEmpty { cleared.insert(Keychain.e2e) } else { cleared.remove(Keychain.e2e) }
            }
            link = nil
            let done = i.warnings.isEmpty ? "Test, then Save." : ""
            message = (["Settings from \"\(i.vault)\" filled in. \(done)".trimmingCharacters(in: .whitespaces)] + i.warnings).joined(separator: "\n")
        } catch let e as SyncException {
            message = e.text
        } catch {
            message = error.localizedDescription
        }
    }

    private func pair(peerOnly: Bool) {
        do {
            let p = try parsePairLink(link: pairLink.trimmingCharacters(in: .whitespacesAndNewlines))
            pairLink = ""
            if !peerOnly { storeSecrets() }
            sync.pair(p, base: form, peerOnly: peerOnly)
            form = sync.settings
            message = peerOnly ? "Paired with \(p.name). Syncing…" : "Paired with \(p.name). It's used whenever you're on the same Wi-Fi."
        } catch let e as SyncException {
            message = e.text
        } catch {
            message = error.localizedDescription
        }
    }
}
