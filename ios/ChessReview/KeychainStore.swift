import Foundation
import Security

/// Minimal Keychain wrapper for the API key (replaces plaintext UserDefaults).
enum KeychainStore {
    private static let service = "com.mission9lab.chessreview"
    private static let account = "api_key"

    static var apiKey: String {
        get { read() ?? "" }
        set {
            if newValue.isEmpty {
                delete()
            } else {
                write(newValue)
            }
        }
    }

    /// Move a legacy UserDefaults key into Keychain once, then remove the plaintext copy.
    static func migrateFromUserDefaultsIfNeeded() {
        let defaults = UserDefaults.standard
        guard let legacy = defaults.string(forKey: "api_key"), !legacy.isEmpty else { return }
        if read() == nil || read()?.isEmpty == true {
            write(legacy)
        }
        defaults.removeObject(forKey: "api_key")
    }

    private static func read() -> String? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        guard status == errSecSuccess, let data = item as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    private static func write(_ value: String) {
        guard let data = value.data(using: .utf8) else { return }
        delete()
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
        ]
        SecItemAdd(query as CFDictionary, nil)
    }

    private static func delete() {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        SecItemDelete(query as CFDictionary)
    }
}
