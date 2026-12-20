import Foundation
import UIKit

/// The sync settings, as Settings › Sync edits them (same fields as Android's
/// `CloudSettings`). Passwords are not in here: they live in the [Keychain].
struct SyncSettings: Codable, Equatable {
    var enabled = false
    /// "webdav", "s3" or "peer" (a paired computer on the same network).
    var backend = "webdav"
    var webdavUrl = ""
    var webdavUser = ""
    /// Folder on the server holding the vault; empty = "Vault Stickies".
    var remoteDir = ""
    var s3Endpoint = ""
    var s3Region = ""
    var s3Bucket = ""
    var s3KeyId = ""
    var s3PathStyle = false
    /// The notes folder inside the vault; empty = "Sticky".
    var vaultPath = ""
    /// Names conflict copies; empty = this iPhone's model.
    var device = ""
    /// "rclone-base64" (Remotely Save) or "" (Remotely Sync's openssl).
    var e2eMethod = ""
    /// The paired computer: its addresses (`host:port`, the last one that worked first).
    var peerAddrs: [String] = []
    var peerFingerprint = ""
    var peerName = ""
    /// The computer's mDNS instance name, to find it again on the network.
    var peerId = ""
    /// With a server backend: also sync straight with the computer when it's on the same Wi-Fi.
    var peerNearby = false

    var paired: Bool { !peerFingerprint.isEmpty && !peerAddrs.isEmpty }
    /// The computer when it's nearby, the server when away.
    var dual: Bool { enabled && backend != "peer" && peerNearby && paired }
    /// Syncs with the paired computer, alone or with a server.
    var usesPeer: Bool { enabled && (backend == "peer" || dual) }

    static let standaloneVault = "Vault Stickies"
    static let standalonePath = "Sticky"

    static func defaultDevice() -> String {
        // iOS no longer tells apps the name you gave your phone; the model will do.
        UIDevice.current.userInterfaceIdiom == .pad ? "iPad" : "iPhone"
    }

    private static let key = "sync_settings"

    static func load(_ d: UserDefaults = .standard) -> SyncSettings {
        guard let data = d.data(forKey: key), let s = try? JSONDecoder().decode(SyncSettings.self, from: data) else { return SyncSettings() }
        return s
    }

    func save(_ d: UserDefaults = .standard) {
        if let data = try? JSONEncoder().encode(self) { d.set(data, forKey: Self.key) }
    }
}
