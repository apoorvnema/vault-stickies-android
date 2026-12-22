import SwiftUI

@main
struct VaultStickiesApp: App {
    @StateObject private var store: NoteStore
    @StateObject private var sync: SyncService
    @StateObject private var router = AppRouter()
    @Environment(\.scenePhase) private var phase

    /// The one sync service, for the background task.
    @MainActor static var shared: SyncService?

    init() {
        let store = NoteStore()
        let sync = SyncService(store: store)
        _store = StateObject(wrappedValue: store)
        _sync = StateObject(wrappedValue: sync)
        Self.shared = sync
        SyncService.registerBackground { VaultStickiesApp.shared }
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(store)
                .environmentObject(sync)
                .environmentObject(router)
                .onOpenURL { router.open($0, store: store) }
        }
        .onChange(of: phase) { p in
            switch p {
            case .active:
                store.reload()
                store.purgeOldTrash()
                sync.setActive(true)
            case .background:
                sync.setActive(false)
                sync.scheduleBackground()
                // Give a sync after the last edit a moment to finish.
                let id = UIApplication.shared.beginBackgroundTask(withName: "sync")
                Task {
                    await sync.sync()
                    UIApplication.shared.endBackgroundTask(id)
                }
            default: break
            }
        }
    }
}

/// The setup screen until a storage location is chosen, then the board. Owns
/// the folder picker and the one alert for links, so neither depends on which
/// screen or sheet is showing.
struct RootView: View {
    @EnvironmentObject var store: NoteStore
    @EnvironmentObject var sync: SyncService
    @EnvironmentObject var router: AppRouter

    var body: some View {
        Group {
            if store.mode == nil { SetupView() } else { BoardView() }
        }
        .tint(Theme.accent)
        .fileImporter(isPresented: $router.pickingFolder, allowedContentTypes: [.folder]) { r in
            switch r {
            case let .success(url):
                do { try store.useFolder(url) } catch {
                    router.alert = .error("Couldn't use that folder: \(error.localizedDescription)")
                }
            case let .failure(e):
                router.alert = .error(e.localizedDescription)
            }
        }
        .alert(router.alert?.title ?? "", isPresented: Binding(get: { router.alert != nil }, set: { if !$0 { router.alert = nil } }),
               presenting: router.alert) { a in
            switch a {
            case let .pair(p):
                Button("Pair") { sync.pair(p) }
                Button("Cancel", role: .cancel) {}
            case .error:
                Button("OK", role: .cancel) {}
            }
        } message: { a in
            Text(a.message(settings: sync.settings))
        }
    }
}

/// Screens and prompts that links and menus open, kept in one place.
@MainActor
final class AppRouter: ObservableObject {
    enum Sheet: String, Identifiable {
        case settings, trash
        var id: String { rawValue }
    }

    enum LinkAlert {
        case pair(PairInfo)
        case error(String)

        var title: String {
            switch self {
            case let .pair(p): return "Sync with \(p.name)?"
            case .error: return "Couldn't use the link"
            }
        }

        /// Android's pair dialog text: what pairing does, and what it replaces.
        func message(settings s: SyncSettings) -> String {
            switch self {
            case let .error(m): return m
            case let .pair(p):
                var parts = ["Notes sync directly with this computer whenever both are on the same network, with no server in between. Changes made on either side show up on the other within seconds."]
                if s.enabled {
                    if s.backend == "peer", s.peerFingerprint != p.fingerprint {
                        parts.append("This replaces the pairing with \(s.peerName.isEmpty ? "another computer" : s.peerName).")
                    } else if s.backend != "peer" {
                        parts.append("Your \(s.backend == "s3" ? "S3" : "WebDAV") server stays: this iPhone syncs with the computer on the same Wi-Fi, and with the server when you're away.")
                    }
                }
                return parts.joined(separator: "\n\n")
            }
        }
    }

    /// The note open in the editor.
    @Published var editing: String?
    @Published var sheet: Sheet?
    @Published var alert: LinkAlert?
    @Published var pickingFolder = false

    /// Opens the Files folder picker, closing a sheet first (a picker can't open over it).
    func pickFolder() {
        guard sheet != nil else { pickingFolder = true; return }
        sheet = nil
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 600_000_000)
            pickingFolder = true
        }
    }

    /// Opens a new note (or checklist) in the editor.
    func newNote(_ store: NoteStore, checklist: Bool = false) {
        sheet = nil
        editing = store.create(color: "yellow", body: checklist ? "- [ ] " : "")
    }

    /// `vaultstickies://` links, as on Android (`DeepLink.kt`):
    /// `board`, `show`, `new`, `open?note=My Note.md`, and `pair?…` from the computer's QR code.
    /// iOS has no floating stickies, so `show` opens the board and `open` the editor.
    func open(_ url: URL, store: NoteStore) {
        guard url.scheme?.lowercased() == "vaultstickies" else { return }
        let host = (url.host ?? "").lowercased()
        let note = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "note" }?.value
        switch host {
        case "pair":
            do {
                let p = try parsePairLink(link: url.absoluteString)
                show(.pair(p))
            } catch let e as SyncException {
                show(.error(e.text))
            } catch {
                show(.error(error.localizedDescription))
            }
        case "new":
            guard store.mode != nil else { return }
            newNote(store)
        case "open":
            sheet = nil
            var n = (note ?? "").trimmingCharacters(in: .whitespaces)
            if let slash = n.lastIndex(of: "/") { n = String(n[n.index(after: slash)...]) }
            if !n.isEmpty, !n.lowercased().hasSuffix(".md") { n += ".md" }
            editing = (!n.isEmpty && store.note(n) != nil) ? n : nil
        default: // board, show, and the bridge plugin's return after a sync
            sheet = nil
            editing = nil
            store.reload()
        }
    }

    /// Shows an alert even when a sheet is up: SwiftUI can't present one over a sheet, so close it first.
    private func show(_ a: LinkAlert) {
        guard sheet != nil else { alert = a; return }
        sheet = nil
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 600_000_000)
            alert = a
        }
    }
}

/// First launch: where should the notes live? (Android's setup screen.)
struct SetupView: View {
    @EnvironmentObject var store: NoteStore
    @EnvironmentObject var router: AppRouter

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text("Vault Stickies").font(.largeTitle.bold())
                Text("Where should your notes live? They are plain Markdown files either way.")
                    .foregroundStyle(.secondary)
                if let p = store.folderProblem {
                    Label(p, systemImage: "exclamationmark.triangle").font(.callout).foregroundStyle(.red)
                }
                VStack(alignment: .leading, spacing: 6) {
                    Button { store.useAppStorage() } label: {
                        Text("Use app storage").frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent).controlSize(.large)
                    Text("Notes stay in this app (Files › On My iPhone › Stickies). No other app needed.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                VStack(alignment: .leading, spacing: 6) {
                    Button { router.pickingFolder = true } label: {
                        Text("Pick a folder").frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.bordered).controlSize(.large)
                    Text("For example your Obsidian vault's Sticky folder (Files › On My iPhone › Obsidian, or iCloud Drive), to share notes with the desktop app through your vault sync. Picking the vault itself uses its Sticky folder.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                Text("You can change this later in Settings.").font(.footnote).foregroundStyle(.secondary)
            }
            .padding(28)
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
        }
        .background(Theme.background)
    }
}
