import Foundation

/// How Obsidian's last sync went, from `.stickies-sync.json`, which the Vault
/// Stickies Bridge Obsidian plugin writes in the notes folder after every
/// Remotely Save run (Android's `SyncStatus`). Times are epoch milliseconds.
struct ObsidianStatus: Equatable {
    static let file = ".stickies-sync.json"
    /// How long "Syncing…" shows after a tap with no news from the plugin.
    static let askWindow: Int64 = 90_000

    var vault: String?
    var syncing = false
    var lastOk: Int64?
    var lastError: Int64?
    var updated: Int64?

    /// Reads the few flat fields needed; nil if the text isn't the status file.
    static func parse(_ text: String) -> ObsidianStatus? {
        guard text.trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix("{"),
              let obj = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any] else { return nil }
        func num(_ k: String) -> Int64? { (obj[k] as? NSNumber).map { $0.int64Value } }
        return ObsidianStatus(vault: obj["vault"] as? String, syncing: (obj["syncing"] as? Bool) ?? false,
                              lastOk: num("last_ok"), lastError: num("last_error"), updated: num("updated"))
    }

    /// The bridge plugin's link that runs Remotely Save in `vault`, then comes back here (`back=1`).
    static func syncLink(vault: String) -> URL? {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-_.~")
        let enc = vault.addingPercentEncoding(withAllowedCharacters: allowed) ?? vault
        return URL(string: "obsidian://vault-stickies?vault=\(enc)&run=sync&back=1")
    }

    func running(now: Int64) -> Bool { syncing && now - (updated ?? 0) < 5 * 60_000 }

    /// True while the tap at `asked` (0 = none) still waits for a newer result.
    func waiting(asked: Int64, now: Int64) -> Bool {
        guard asked > 0 else { return false }
        func fresh(_ t: Int64?) -> Bool { (t ?? 0) > asked }
        return !(fresh(lastOk) || fresh(lastError) || now - asked > Self.askWindow)
    }

    func failed() -> Bool { lastError != nil && (lastOk == nil || lastError! > lastOk!) }

    func text(now: Int64, asked: Int64 = 0) -> String {
        if running(now: now) || waiting(asked: asked, now: now) { return "Syncing…" }
        if failed(), let e = lastError { return "Sync failed \(ago(e, now: now))" }
        if let ok = lastOk { return "Synced \(ago(ok, now: now))" }
        return "Sync"
    }
}

/// "just now", "N min ago", "N h ago" or "on <date>", as on the desktop and Android.
func ago(_ ms: Int64, now: Int64) -> String {
    let s = Int((Double(now - ms) / 1000).rounded())
    if s < 45 { return "just now" }
    let m = Int((Double(s) / 60).rounded())
    if m < 60 { return "\(m) min ago" }
    let h = Int((Double(m) / 60).rounded())
    if h < 24 { return "\(h) h ago" }
    let f = DateFormatter()
    f.dateStyle = .short
    return "on " + f.string(from: Date(timeIntervalSince1970: TimeInterval(ms) / 1000))
}

func nowMs() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

/// Takes turns with Obsidian when it syncs the same folder on this phone
/// (Remotely Sync or Remotely Save, through the Vault Stickies Bridge plugin),
/// so the two never sync at once and make needless conflict copies. Same
/// rules as Android's `ObsidianTurns` and the desktop's `turns` module:
/// the bridge raises `syncing` in `.stickies-sync.json` while Obsidian syncs,
/// the app raises its own in `.stickies-app-sync.json`; each waits for the
/// other, and if both start at once the app gives way. A flag not refreshed
/// for 3 minutes is from a run that died.
enum ObsidianTurns {
    static let appFlag = ".stickies-app-sync.json"
    static let staleMs: Int64 = 3 * 60_000
    static let waitingMessage = "Waiting for Obsidian to finish syncing…"

    struct Flag {
        var backend: String
        var device: String
        var syncing = false
        var updated: Int64 = 0
        var lastOk: Int64?
        var lastError: Int64?
        var enabled = true

        func json() -> String {
            func str(_ v: String) -> String { "\"" + v.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "\"", with: "\\\"") + "\"" }
            return """
            {
              "app": "Vault Stickies",
              "enabled": \(enabled),
              "backend": \(str(backend)),
              "device": \(str(device)),
              "syncing": \(syncing),
              "updated": \(updated),
              "last_ok": \(lastOk.map(String.init) ?? "null"),
              "last_error": \(lastError.map(String.init) ?? "null")
            }
            """
        }
    }

    /// True while the bridge's flag says Obsidian is syncing.
    static func obsidianSyncing(_ bridgeFlag: String?, now: Int64 = nowMs()) -> Bool {
        guard let s = bridgeFlag.flatMap(ObsidianStatus.parse), let u = s.updated else { return false }
        return s.syncing && now - u < staleMs && u <= now + 60_000
    }
}
