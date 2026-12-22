import BackgroundTasks
import Foundation
import Network

/// The text of an error from the sync engine.
extension SyncException {
    var text: String {
        switch self {
        case let .Offline(msg), let .Auth(msg), let .Settings(msg), let .Failed(msg): return msg
        }
    }
    var offline: Bool { if case .Offline = self { return true } else { return false } }
}

/// Syncs the notes folder by itself, with the same engine and the same rules
/// as the Android app (`CloudSync.kt`):
/// - a WebDAV or S3 server, in Remotely Sync's / Remotely Save's format;
/// - or the paired computer (Vault Stickies on the desktop) on the same Wi-Fi;
/// - or both: the computer when it's nearby, the server when away.
/// An edit syncs 2 s later; while the app is open the computer is watched
/// (it answers as soon as its notes change) or the server checked every 30 s.
@MainActor
final class SyncService: ObservableObject {
    struct Status: Equatable {
        var syncing = false
        var lastOk: Date?
        var lastError: Date?
        var message: String?
    }

    enum Outcome {
        case done(changedLocal: Bool, summary: String?)
        case failed(message: String, offline: Bool)
        case off
        /// Obsidian was syncing the same folder the whole time: skipped this round.
        case busy
    }

    static let debounce: TimeInterval = 2
    static let pollEvery: TimeInterval = 30
    static let backgroundTask = "app.vaultstickies.ios.sync"
    private static let state = "sync-state.json"
    /// The computer's own state when the phone also syncs with a server.
    private static let peerState = "sync-state-peer.json"
    /// After the computer didn't answer, the server is used for this long without asking it again.
    private static let computerDownFor: TimeInterval = 60

    @Published private(set) var settings = SyncSettings.load()
    @Published private(set) var status = Status()
    /// Obsidian's own sync (the bridge plugin's report), when the notes are in a vault folder.
    @Published private(set) var obsidian: ObsidianStatus?
    /// When the Sync button last asked Obsidian to sync (epoch ms; 0 = never).
    @Published var obsidianAsked: Int64 = 0

    let store: NoteStore
    private var debounceTask: Task<Void, Never>?
    private var last: Task<Outcome, Never>?
    private var computerDownUntil = Date.distantPast
    private let path = NWPathMonitor()
    private var onLan = true
    /// The app is in the foreground: keep the "while open" loop running.
    private var active = false
    private var watcher: Task<Void, Never>?

    init(store: NoteStore) {
        self.store = store
        let d = UserDefaults.standard
        status.lastOk = d.object(forKey: "sync_last_ok") as? Date
        status.lastError = d.object(forKey: "sync_last_error") as? Date
        status.message = d.string(forKey: "sync_message")
        path.pathUpdateHandler = { [weak self] p in
            let lan = p.usesInterfaceType(.wifi) || p.usesInterfaceType(.wiredEthernet)
            Task { @MainActor in self?.onLan = lan }
        }
        path.start(queue: .global(qos: .utility))
        store.onLocalChange = { [weak self] in self?.schedule() }
        store.onFolderChange = { [weak self] in
            self?.refreshObsidian()
            self?.restartWatcher()
        }
        refreshObsidian()
    }

    // MARK: foreground

    /// The app came to the foreground (true) or left it. While in front, the
    /// app syncs at once, then watches the computer or checks the server.
    func setActive(_ a: Bool) {
        active = a
        if a { refreshObsidian() }
        restartWatcher()
    }

    /// Starts the "while open" loop again, e.g. after pairing or changing
    /// settings, so a first sync that failed (the Local Network prompt was
    /// still up, the computer was asleep) is retried without reopening the app.
    private func restartWatcher() {
        watcher?.cancel()
        watcher = nil
        guard active, settings.enabled else { return }
        watcher = Task { [weak self] in await self?.whileOpen() }
    }

    /// Re-reads Obsidian's sync report from the notes folder.
    func refreshObsidian() {
        let o = store.readFlag(ObsidianStatus.file).flatMap(ObsidianStatus.parse)
        if o != obsidian { obsidian = o }
    }

    /// The Sync button's text: the app's own sync, or Obsidian's.
    func statusText(now: Date = Date()) -> String? {
        if settings.enabled {
            if status.syncing { return "Syncing…" }
            if let e = status.lastError, status.lastOk.map({ e > $0 }) ?? true { return "Sync failed \(ago(ms(e), now: ms(now)))" }
            if let ok = status.lastOk { return "Synced \(ago(ms(ok), now: ms(now)))" }
            return "Sync"
        }
        return obsidian?.text(now: ms(now), asked: obsidianAsked)
    }

    var failed: Bool {
        if settings.enabled { return !status.syncing && status.lastError.map { e in status.lastOk.map { e > $0 } ?? true } == true }
        return obsidian.map { !$0.running(now: nowMs()) && $0.failed() } ?? false
    }

    var busy: Bool {
        if settings.enabled { return status.syncing }
        return obsidian.map { $0.running(now: nowMs()) || $0.waiting(asked: obsidianAsked, now: nowMs()) } ?? false
    }

    /// The link that asks Obsidian to sync this vault and come back, when the
    /// notes are in a vault and the bridge plugin has reported in.
    func obsidianSyncLink() -> URL? {
        guard let v = obsidian?.vault, !v.isEmpty else { return nil }
        return ObsidianStatus.syncLink(vault: v)
    }

    private func ms(_ d: Date) -> Int64 { Int64(d.timeIntervalSince1970 * 1000) }

    private var stateDir: URL {
        let d = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }

    // MARK: settings

    func update(_ s: SyncSettings) {
        s.save()
        settings = s
        if s.enabled {
            schedule(after: 0)
        } else {
            status = Status()
            // Obsidian no longer needs to wait for the app.
            store.deleteFlag(ObsidianTurns.appFlag)
        }
        scheduleBackground()
        restartWatcher()
    }

    /// Saves a pairing from the computer's QR code and starts syncing with it.
    /// A phone already syncing with a server keeps it, for when it's away from
    /// the computer, unless `peerOnly`.
    func pair(_ p: PairInfo, base: SyncSettings? = nil, peerOnly: Bool? = nil) {
        var s = base ?? settings
        let only = peerOnly ?? (!s.enabled || s.backend == "peer")
        guard Keychain.set(Keychain.peer, p.token) else {
            setStatus { $0.lastError = Date(); $0.message = "Couldn't save the pairing: the Keychain refused it. Reinstall the app, then pair again." }
            return
        }
        if s.peerFingerprint != p.fingerprint { try? FileManager.default.removeItem(at: stateDir.appendingPathComponent(Self.peerState)) }
        s.enabled = true
        if only { s.backend = "peer" }
        s.peerNearby = !only
        s.peerAddrs = p.addrs
        s.peerFingerprint = p.fingerprint
        s.peerName = p.name
        s.peerId = p.id
        computerDownUntil = .distantPast
        update(s)
    }

    /// Forgets the paired computer. A phone that also used a server keeps syncing with it.
    func unpair() {
        Keychain.set(Keychain.peer, "")
        try? FileManager.default.removeItem(at: stateDir.appendingPathComponent(Self.peerState))
        var s = settings
        s.enabled = s.enabled && s.backend != "peer"
        s.peerNearby = false
        s.peerAddrs = []
        s.peerFingerprint = ""
        s.peerName = ""
        s.peerId = ""
        update(s)
    }

    // MARK: the job

    struct Job {
        let remote: RemoteSettings
        let opts: SyncOptions
        let statePath: String
    }

    /// `peer`: sync with the paired computer rather than the server.
    func job(_ s: SyncSettings, secret: (String) -> String = Keychain.get, peer: Bool? = nil) -> Job {
        let toPeer = peer ?? (s.backend == "peer")
        let remote = RemoteSettings(
            backend: toPeer ? "peer" : s.backend,
            webdavUrl: s.webdavUrl, webdavUser: s.webdavUser, webdavPassword: secret(Keychain.webdav),
            webdavDir: s.remoteDir.isEmpty ? SyncSettings.standaloneVault : s.remoteDir,
            s3Endpoint: s.s3Endpoint, s3Region: s.s3Region, s3Bucket: s.s3Bucket, s3KeyId: s.s3KeyId,
            s3Secret: secret(Keychain.s3), s3PathStyle: s.s3PathStyle,
            peerAddrs: s.peerAddrs.joined(separator: ","), peerFingerprint: s.peerFingerprint, peerToken: secret(Keychain.peer))
        // Each route keeps its own state; a phone with both lets each one see the other's.
        let two = s.dual
        let mine = stateDir.appendingPathComponent(two && toPeer ? Self.peerState : Self.state).path
        let other = stateDir.appendingPathComponent(two && toPeer ? Self.state : Self.peerState).path
        let opts = SyncOptions(
            vaultPath: s.vaultPath.isEmpty ? SyncSettings.standalonePath : s.vaultPath,
            e2ePassword: secret(Keychain.e2e),
            device: s.device.isEmpty ? SyncSettings.defaultDevice() : s.device,
            localId: "ios:" + store.dir.path,
            siblingStatePath: two ? other : "",
            e2eMethod: s.e2eMethod)
        return Job(remote: remote, opts: opts, statePath: mine)
    }

    /// Which ways to sync, in order: true for the paired computer, false for the server.
    static func routes(_ s: SyncSettings, onLan: Bool, computerDown: Bool) -> [Bool] {
        if s.backend == "peer" { return [true] }
        if !s.dual { return [false] }
        if !onLan || computerDown { return [false] }
        return [true, false]
    }

    // MARK: running

    /// Syncs soon; a later call within the debounce replaces this one.
    func schedule(after delay: TimeInterval = SyncService.debounce) {
        guard settings.enabled else { return }
        debounceTask?.cancel()
        debounceTask = Task { [weak self] in
            if delay > 0 { try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000)) }
            guard !Task.isCancelled else { return }
            _ = await self?.sync()
        }
    }

    /// Runs a sync now, after any sync already running. `retryComputer`: try
    /// the computer even if it didn't answer a moment ago (Sync button).
    @discardableResult
    func sync(retryComputer: Bool = false) async -> Outcome {
        let prev = last
        let t = Task { [weak self] () -> Outcome in
            _ = await prev?.value
            guard let self else { return .off }
            return await self.run(retryComputer: retryComputer)
        }
        last = t
        return await t.value
    }

    var isSyncing: Bool { status.syncing }

    private func run(retryComputer: Bool) async -> Outcome {
        let s = settings
        guard s.enabled, store.mode != nil else { return .off }
        // Take turns with Obsidian syncing the same folder on this phone.
        let shared = store.sharedWithObsidian
        let dir = store.dir
        var flag = ObsidianTurns.Flag(backend: s.backend, device: job(s).opts.device,
                                      lastOk: status.lastOk.map(ms), lastError: status.lastError.map(ms))
        if shared {
            if ObsidianTurns.obsidianSyncing(store.readFlag(ObsidianStatus.file)) { setStatus { $0.message = ObsidianTurns.waitingMessage } }
            guard await takeTurn(flag, dir: dir) else { return .busy }
        }
        setStatus { $0.syncing = true; if $0.message == ObsidianTurns.waitingMessage { $0.message = nil } }
        var out: Outcome = .off
        var computerError: String?
        for peer in Self.routes(s, onLan: onLan, computerDown: !retryComputer && Date() < computerDownUntil) {
            out = await attempt(s, peer: peer)
            // The paired computer moved to another address: look for it on the network, then retry once.
            if peer, case .failed(_, true) = out, await rediscover() {
                out = await attempt(settings, peer: true)
            }
            if peer && s.dual {
                if case .failed(let m, let off) = out {
                    if off { computerDownUntil = Date().addingTimeInterval(Self.computerDownFor) } else { computerError = m }
                } else {
                    computerDownUntil = .distantPast
                }
            }
            if case .failed = out { continue }
            break
        }
        switch out {
        case let .done(changed, summary):
            var msg = summary
            if let e = computerError {
                msg = ["Couldn't sync with \(s.peerName.isEmpty ? "your computer" : s.peerName): \(e)", summary].compactMap { $0 }.joined(separator: ". ")
            }
            setStatus { $0.syncing = false; $0.lastOk = Date(); $0.lastError = nil; $0.message = msg }
            if changed { store.reload() }
        case let .failed(m, offline):
            let off = s.backend == "peer" ? "Computer not reachable (same Wi-Fi? app running?)" : "No connection"
            setStatus { $0.syncing = false; $0.lastError = Date(); $0.message = offline ? off : m }
        case .off, .busy:
            setStatus { $0.syncing = false }
        }
        if shared {
            flag.syncing = false
            flag.updated = nowMs()
            if case .done = out { flag.lastOk = nowMs(); flag.lastError = nil } else { flag.lastError = nowMs() }
            NoteStore.writeFlag(dir, ObsidianTurns.appFlag, flag.json())
            refreshObsidian()
        }
        return out
    }

    /// Waits until Obsidian isn't syncing, then raises the app's flag. False
    /// when Obsidian was still syncing after 90 s: skip this run.
    private func takeTurn(_ flag: ObsidianTurns.Flag, dir: URL, pollMs: UInt64 = 2_000, maxWaitMs: Int64 = 90_000) async -> Bool {
        let start = nowMs()
        var f = flag
        func obsidianBusy() -> Bool {
            ObsidianTurns.obsidianSyncing(try? String(contentsOf: dir.appendingPathComponent(ObsidianStatus.file), encoding: .utf8))
        }
        while true {
            while obsidianBusy() {
                if nowMs() - start >= maxWaitMs || Task.isCancelled { return false }
                try? await Task.sleep(nanoseconds: pollMs * 1_000_000)
            }
            f.syncing = true
            f.updated = nowMs()
            NoteStore.writeFlag(dir, ObsidianTurns.appFlag, f.json())
            if !obsidianBusy() { return true }
            // Both started at once: the app gives way.
            f.syncing = false
            f.updated = nowMs()
            NoteStore.writeFlag(dir, ObsidianTurns.appFlag, f.json())
            if nowMs() - start >= maxWaitMs || Task.isCancelled { return false }
            try? await Task.sleep(nanoseconds: pollMs * 1_000_000)
        }
    }

    private func attempt(_ s: SyncSettings, peer: Bool) async -> Outcome {
        let j = job(s, peer: peer)
        let folder = FileFolder(store.dir)
        let r: Result<SyncResult, Error> = await Task.detached {
            Result { try syncFolder(folder: folder, remote: j.remote, opts: j.opts, statePath: j.statePath) }
        }.value
        switch r {
        case let .success(res):
            if peer, let a = res.peerAddr { rememberAddr(a) }
            return .done(changedLocal: res.changedLocal, summary: res.summary)
        case let .failure(e as SyncException):
            return .failed(message: e.text, offline: e.offline)
        case let .failure(e):
            return .failed(message: e.localizedDescription, offline: false)
        }
    }

    /// Puts the computer's address that answered first in line.
    private func rememberAddr(_ addr: String) {
        guard settings.peerAddrs.first != addr else { return }
        var s = settings
        s.peerAddrs = Array(([addr] + s.peerAddrs.filter { $0 != addr }).prefix(6))
        s.save()
        settings = s
    }

    /// Finds the paired computer on the network; true when it was found at a new address.
    private func rediscover() async -> Bool {
        let id = settings.peerId
        guard !id.isEmpty, let addr = await PeerFinder.find(id: id), settings.peerAddrs.first != addr else { return false }
        rememberAddr(addr)
        return true
    }

    /// The open app's poll: one cheap request, then a full sync only when the server has something new.
    func poll() async {
        let s = settings
        guard s.enabled, !status.syncing else { return }
        let j = job(s)
        let changed: Bool = await Task.detached {
            (try? remoteHasChanges(remote: j.remote, opts: j.opts, statePath: j.statePath)) ?? false
        }.value
        if changed { await sync() }
    }

    /// While the app is open: syncs once, then waits on the computer for
    /// changes, or checks the server every 30 s. Ends when the task is cancelled.
    func whileOpen() async {
        guard settings.enabled else { return }
        await sync()
        var since = ""
        var wasAway = false
        while !Task.isCancelled {
            let s = settings
            if !s.enabled { return }
            if !s.usesPeer || (s.dual && !onLan) {
                since = ""
                wasAway = s.dual
                try? await Task.sleep(nanoseconds: UInt64(Self.pollEvery * 1_000_000_000))
                await poll()
                continue
            }
            let j = job(s, peer: true)
            let wait: UInt64 = since.isEmpty ? 0 : 25_000
            let r: Result<String, Error> = await Task.detached { [since] in
                Result { try peerWait(remote: j.remote, device: j.opts.device, since: since, timeoutMs: wait) }
            }.value
            switch r {
            case let .success(token):
                // Back near the computer: sync with it at once.
                if wasAway && s.dual { wasAway = false; await sync(retryComputer: true) }
                if !since.isEmpty && token != since { await sync() }
                since = token
            case let .failure(e):
                since = ""
                wasAway = true
                if (e as? SyncException)?.offline == true { _ = await rediscover() }
                if s.dual { await poll() }
                try? await Task.sleep(nanoseconds: UInt64(Self.pollEvery * 1_000_000_000))
            }
        }
    }

    // MARK: status

    private func setStatus(_ f: (inout Status) -> Void) {
        var s = status
        f(&s)
        status = s
        let d = UserDefaults.standard
        d.set(s.lastOk, forKey: "sync_last_ok")
        d.set(s.lastError, forKey: "sync_last_error")
        d.set(s.message, forKey: "sync_message")
    }

    // MARK: background

    /// Registers the background sync. Call once, before the app finishes launching.
    static func registerBackground(_ service: @escaping @MainActor () -> SyncService?) {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: backgroundTask, using: nil) { task in
            let t = Task { @MainActor in
                let out = await service()?.sync() ?? .off
                service()?.scheduleBackground()
                if case .failed = out { task.setTaskCompleted(success: false) } else { task.setTaskCompleted(success: true) }
            }
            task.expirationHandler = { t.cancel() }
        }
    }

    /// Asks iOS for a sync in about 15 minutes (iOS decides when, if at all).
    func scheduleBackground() {
        BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.backgroundTask)
        guard settings.enabled else { return }
        let r = BGAppRefreshTaskRequest(identifier: Self.backgroundTask)
        r.earliestBeginDate = Date().addingTimeInterval(15 * 60)
        try? BGTaskScheduler.shared.submit(r)
    }
}

/// Finds the paired computer on the network by its mDNS name (Bonjour).
@MainActor
final class PeerFinder: NSObject, NetServiceBrowserDelegate, NetServiceDelegate {
    private let id: String
    private let browser = NetServiceBrowser()
    private var service: NetService?
    private var done: ((String?) -> Void)?

    private init(id: String) { self.id = id }

    /// `host:port` of the computer with `id`, or nil when it isn't found within `timeout`.
    static func find(id: String, timeout: TimeInterval = 6) async -> String? {
        let f = PeerFinder(id: id)
        return await withCheckedContinuation { (c: CheckedContinuation<String?, Never>) in
            f.done = { c.resume(returning: $0) }
            f.browser.delegate = f
            f.browser.searchForServices(ofType: "_vaultstickies._tcp.", inDomain: "local.")
            DispatchQueue.main.asyncAfter(deadline: .now() + timeout) { f.finish(nil) }
        }
    }

    private func finish(_ v: String?) {
        guard let d = done else { return }
        done = nil
        browser.stop()
        service?.stop()
        d(v)
    }

    nonisolated func netServiceBrowser(_ b: NetServiceBrowser, didFind s: NetService, moreComing: Bool) {
        Task { @MainActor in
            guard s.name == self.id, self.service == nil else { return }
            self.service = s
            s.delegate = self
            s.resolve(withTimeout: 5)
        }
    }

    nonisolated func netServiceDidResolveAddress(_ s: NetService) {
        let port = s.port
        let v4 = (s.addresses ?? []).compactMap { data -> String? in
            data.withUnsafeBytes { raw -> String? in
                guard let sa = raw.baseAddress?.assumingMemoryBound(to: sockaddr.self), sa.pointee.sa_family == sa_family_t(AF_INET) else { return nil }
                var addr = raw.baseAddress!.assumingMemoryBound(to: sockaddr_in.self).pointee.sin_addr
                var buf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
                guard inet_ntop(AF_INET, &addr, &buf, socklen_t(INET_ADDRSTRLEN)) != nil else { return nil }
                return String(cString: buf)
            }
        }.first
        Task { @MainActor in self.finish(v4.map { "\($0):\(port)" }) }
    }

    nonisolated func netService(_ s: NetService, didNotResolve errorDict: [String: NSNumber]) {
        Task { @MainActor in self.finish(nil) }
    }
}
