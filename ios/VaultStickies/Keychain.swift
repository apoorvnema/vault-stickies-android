import Foundation
import Security

/// Passwords for sync (WebDAV password, S3 secret key, encryption password,
/// the paired computer's token), in the iOS Keychain, this device only.
enum Keychain {
    static let webdav = "webdav_password"
    static let s3 = "s3_secret"
    static let e2e = "e2e_password"
    static let peer = "peer_token"

    private static let service = "app.vaultstickies.sync"

    private static func query(_ name: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: name]
    }

    static func get(_ name: String) -> String {
        var q = query(name)
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: AnyObject?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let d = out as? Data else { return "" }
        return String(decoding: d, as: UTF8.self)
    }

    static func has(_ name: String) -> Bool { !get(name).isEmpty }

    /// An empty value removes the secret. False when the Keychain refused it
    /// (an app signed without Keychain access, for example).
    @discardableResult
    static func set(_ name: String, _ value: String) -> Bool {
        SecItemDelete(query(name) as CFDictionary)
        guard !value.isEmpty else { return true }
        var q = query(name)
        q[kSecValueData as String] = Data(value.utf8)
        q[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        return SecItemAdd(q as CFDictionary, nil) == errSecSuccess
    }
}
