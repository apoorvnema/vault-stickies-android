import SwiftUI

@main
struct VaultStickiesApp: App {
    @StateObject private var store: NoteStore
    @StateObject private var sync: SyncService
    @Environment(\.scenePhase) private var phase
    @State private var watcher: Task<Void, Never>?
    @State private var pairPrompt: PairPrompt?
    @State private var linkError: String?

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
            BoardView()
                .environmentObject(store)
                .environmentObject(sync)
                .onOpenURL(perform: open)
                .alert(item: $pairPrompt) { p in
                    Alert(
                        title: Text("Pair with \(p.info.name)?"),
                        message: Text(sync.settings.enabled && sync.settings.backend != "peer"
                                      ? "This iPhone will sync straight with the computer whenever it's on the same Wi-Fi, and with your server when away."
                                      : "This iPhone will sync its notes with the computer whenever both are on the same network."),
                        primaryButton: .default(Text("Pair")) { sync.pair(p.info) },
                        secondaryButton: .cancel())
                }
                .alert("Couldn't use the link", isPresented: Binding(get: { linkError != nil }, set: { if !$0 { linkError = nil } })) {
                    Button("OK") {}
                } message: { Text(linkError ?? "") }
        }
        .onChange(of: phase) { p in
            switch p {
            case .active:
                store.reload()
                store.purgeOldTrash()
                watcher?.cancel()
                watcher = Task { await sync.whileOpen() }
            case .background:
                watcher?.cancel()
                watcher = nil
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

    /// `vaultstickies://pair?…` from the computer's QR code.
    private func open(_ url: URL) {
        guard url.scheme == "vaultstickies" else { return }
        do {
            pairPrompt = PairPrompt(info: try parsePairLink(link: url.absoluteString))
        } catch let e as SyncException {
            linkError = e.text
        } catch {
            linkError = error.localizedDescription
        }
    }
}
