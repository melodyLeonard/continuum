import Foundation
import Security

/// Each install gets its own RSA key and self-signed certificate, kept in the Keychain.
/// The TV remembers paired remotes by certificate, so a key shared by every copy of the app
/// would let anyone with the app control any TV that someone else had paired. Never ship one.
enum ClientIdentity {
    private static let legacyLabel = "app.continuum.remote.client"
    private static var label = legacyLabel + ".unique"

    static func distinctIdentity() -> SecIdentity? {
        label = legacyLabel + ".unique"
        return find() ?? create()
    }

    static func rememberPairing() {
        UserDefaults.standard.set(label != legacyLabel, forKey: "useDistinctIdentity")
    }

    private static func existingOrNew() -> SecIdentity? {
        if !UserDefaults.standard.bool(forKey: "useDistinctIdentity") {
            label = legacyLabel
            if let id = find() { return id }
        }
        return distinctIdentity()
    }

    /// macOS: the modern (data-protection) keychain needs a properly signed app; fall back to the login keychain.
    private static var useDataProtection = true

    static func load() -> SecIdentity? {
        if let id = existingOrNew() { return id }
        #if os(macOS)
        useDataProtection = false
        return existingOrNew()
        #else
        return nil
        #endif
    }

    private static func baseQuery() -> [String: Any] {
        var q: [String: Any] = [kSecAttrLabel as String: label]
        #if os(macOS)
        if useDataProtection { q[kSecUseDataProtectionKeychain as String] = true }
        #endif
        return q
    }

    private static func find() -> SecIdentity? {
        var q = baseQuery()
        q[kSecClass as String] = kSecClassIdentity
        q[kSecReturnRef as String] = true
        var out: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let o = out else { return nil }
        return (o as! SecIdentity)
    }

    private static func create() -> SecIdentity? {
        var attrs = baseQuery()
        attrs[kSecAttrKeyType as String] = kSecAttrKeyTypeRSA
        attrs[kSecAttrKeySizeInBits as String] = 2048
        attrs[kSecPrivateKeyAttrs as String] = [kSecAttrIsPermanent as String: true, kSecAttrLabel as String: label]
        var err: Unmanaged<CFError>?
        guard let priv = SecKeyCreateRandomKey(attrs as CFDictionary, &err),
              let pub = SecKeyCopyPublicKey(priv),
              let pubDER = SecKeyCopyExternalRepresentation(pub, nil) as Data?,
              let certDER = selfSigned(publicKeyPKCS1: pubDER, key: priv),
              let cert = SecCertificateCreateWithData(nil, certDER as CFData) else { return nil }
        var add = baseQuery()
        add[kSecClass as String] = kSecClassCertificate
        add[kSecValueRef as String] = cert
        let st = SecItemAdd(add as CFDictionary, nil)
        guard st == errSecSuccess || st == errSecDuplicateItem else { return nil }
        return find()
    }

    // MARK: - Minimal DER encoder for an X.509 v3 self-signed certificate

    private static func tlv(_ tag: UInt8, _ body: [UInt8]) -> [UInt8] {
        var out: [UInt8] = [tag]; let n = body.count
        if n < 0x80 { out.append(UInt8(n)) }
        else { var l: [UInt8] = []; var v = n; while v > 0 { l.insert(UInt8(v & 0xFF), at: 0); v >>= 8 }; out.append(0x80 | UInt8(l.count)); out += l }
        return out + body
    }
    private static func seq(_ parts: [UInt8]...) -> [UInt8] { tlv(0x30, parts.flatMap { $0 }) }
    private static func oid(_ b: [UInt8]) -> [UInt8] { tlv(0x06, b) }
    private static func utcTime(_ d: Date) -> [UInt8] {
        let f = DateFormatter(); f.locale = Locale(identifier: "en_US_POSIX"); f.timeZone = TimeZone(identifier: "UTC")
        f.dateFormat = "yyMMddHHmmss'Z'"
        return tlv(0x17, Array(f.string(from: d).utf8))
    }
    private static func generalizedTime(_ d: Date) -> [UInt8] {
        let f = DateFormatter(); f.locale = Locale(identifier: "en_US_POSIX"); f.timeZone = TimeZone(identifier: "UTC")
        f.dateFormat = "yyyyMMddHHmmss'Z'"
        return tlv(0x18, Array(f.string(from: d).utf8))
    }

    private static func selfSigned(publicKeyPKCS1: Data, key: SecKey) -> Data? {
        let sha256RSA = seq(oid([0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x01, 0x0B]), [0x05, 0x00])
        let rsaEnc = seq(oid([0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x01, 0x01]), [0x05, 0x00])
        let cn = "Continuum Remote " + UUID().uuidString
        let name = seq(tlv(0x31, seq(oid([0x55, 0x04, 0x03]), tlv(0x0C, Array(cn.utf8)))))
        var serial = [UInt8](repeating: 0, count: 16); _ = SecRandomCopyBytes(kSecRandomDefault, 16, &serial); serial[0] &= 0x7F
        let now = Date()
        let validity = seq(utcTime(now.addingTimeInterval(-86400)), generalizedTime(now.addingTimeInterval(86400 * 365 * 30)))
        let spki = seq(rsaEnc, tlv(0x03, [0x00] + [UInt8](publicKeyPKCS1)))
        let tbs = seq(tlv(0xA0, tlv(0x02, [0x02])), tlv(0x02, serial), sha256RSA, name, validity, name, spki)
        var err: Unmanaged<CFError>?
        guard let sig = SecKeyCreateSignature(key, .rsaSignatureMessagePKCS1v15SHA256, Data(tbs) as CFData, &err) as Data? else { return nil }
        return Data(seq(tbs, sha256RSA, tlv(0x03, [0x00] + [UInt8](sig))))
    }
}
