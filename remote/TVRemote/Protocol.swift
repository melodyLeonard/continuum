import Foundation
import Network
import Security
import CryptoKit

// MARK: - Minimal protobuf encode/decode

struct PB {
    var data = Data()
    mutating func varint(_ v: UInt64) {
        var v = v
        while v >= 0x80 { data.append(UInt8(v & 0x7F) | 0x80); v >>= 7 }
        data.append(UInt8(v))
    }
    mutating func int(_ field: Int, _ v: Int) { varint(UInt64(field << 3)); varint(UInt64(v)) }
    mutating func bytes(_ field: Int, _ d: Data) { varint(UInt64(field << 3 | 2)); varint(UInt64(d.count)); data.append(d) }
    mutating func string(_ field: Int, _ s: String) { bytes(field, Data(s.utf8)) }
    mutating func msg(_ field: Int, _ build: (inout PB) -> Void) { var m = PB(); build(&m); bytes(field, m.data) }
    static func make(_ build: (inout PB) -> Void) -> Data { var m = PB(); build(&m); return m.data }
}

enum PBValue { case varint(UInt64), bytes(Data) }

func readVarint(_ b: [UInt8], _ i: inout Int) -> UInt64? {
    var r: UInt64 = 0, s: UInt64 = 0
    while i < b.count {
        let x = b[i]; i += 1
        r |= UInt64(x & 0x7F) << s
        if x & 0x80 == 0 { return r }
        s += 7
        if s > 63 { return nil }
    }
    return nil
}

func pbParse(_ d: Data) -> [(Int, PBValue)] {
    let b = [UInt8](d); var i = 0; var out: [(Int, PBValue)] = []
    while i < b.count {
        guard let key = readVarint(b, &i) else { break }
        let f = Int(key >> 3)
        switch key & 7 {
        case 0: guard let v = readVarint(b, &i) else { return out }; out.append((f, .varint(v)))
        case 2:
            guard let l = readVarint(b, &i), i + Int(l) <= b.count else { return out }
            out.append((f, .bytes(Data(b[i..<i + Int(l)])))); i += Int(l)
        case 1: i += 8
        case 5: i += 4
        default: return out
        }
    }
    return out
}

extension Array where Element == (Int, PBValue) {
    func int(_ f: Int) -> Int? { for (k, v) in self where k == f { if case .varint(let x) = v { return Int(x) } }; return nil }
    func sub(_ f: Int) -> Data? { for (k, v) in self where k == f { if case .bytes(let x) = v { return x } }; return nil }
    func has(_ f: Int) -> Bool { contains { $0.0 == f } }
}

// MARK: - Certificates

func loadIdentity() -> SecIdentity? { ClientIdentity.load() }

/// RSA public key -> (modulus, exponent) with leading zero bytes stripped.
func rsaParts(_ key: SecKey) -> (Data, Data)? {
    guard let der = SecKeyCopyExternalRepresentation(key, nil) as Data? else { return nil }
    let b = [UInt8](der); var i = 0
    func len() -> Int {
        var l = Int(b[i]); i += 1
        if l & 0x80 != 0 { let n = l & 0x7F; l = 0; for _ in 0..<n { l = (l << 8) | Int(b[i]); i += 1 } }
        return l
    }
    guard b.count > 8, b[0] == 0x30 else { return nil }
    i = 1; _ = len()
    guard b[i] == 0x02 else { return nil }; i += 1
    let nl = len(); var n = Array(b[i..<i + nl]); i += nl
    guard i < b.count, b[i] == 0x02 else { return nil }; i += 1
    let el = len(); var e = Array(b[i..<i + el])
    while n.first == 0 { n.removeFirst() }
    while e.first == 0 { e.removeFirst() }
    return (Data(n), Data(e))
}

func clientKeyParts(_ id: SecIdentity) -> (Data, Data)? {
    var cert: SecCertificate?
    guard SecIdentityCopyCertificate(id, &cert) == errSecSuccess, let c = cert, let k = SecCertificateCopyKey(c) else { return nil }
    return rsaParts(k)
}

// MARK: - TLS link with varint length framing

final class TLSLink {
    final class KeyBox { var serverKey: (Data, Data)? }
    let conn: NWConnection
    let box = KeyBox()
    private var buffer = Data()
    var onMessage: ((Data) -> Void)?
    var onState: ((NWConnection.State) -> Void)?
    var onClose: (() -> Void)?

    init(host: String, port: UInt16, identity: SecIdentity) {
        let tls = NWProtocolTLS.Options()
        let sec = tls.securityProtocolOptions
        if let sid = sec_identity_create(identity) { sec_protocol_options_set_local_identity(sec, sid) }
        let box = self.box
        sec_protocol_options_set_verify_block(sec, { _, trust, complete in
            let t = sec_trust_copy_ref(trust).takeRetainedValue()
            if let chain = SecTrustCopyCertificateChain(t) as? [SecCertificate],
               let c = chain.first, let k = SecCertificateCopyKey(c) {
                box.serverKey = rsaParts(k)
            }
            complete(true) // TV uses a self-signed cert
        }, .main)
        let tcp = NWProtocolTCP.Options()
        tcp.connectionTimeout = 2          // fail fast if the TV isn't answering, then retry
        tcp.noDelay = true                 // send key presses immediately
        tcp.enableKeepalive = true
        tcp.keepaliveIdle = 3; tcp.keepaliveInterval = 2; tcp.keepaliveCount = 2
        let params = NWParameters(tls: tls, tcp: tcp)
        params.serviceClass = .interactiveVoice
        params.prohibitedInterfaceTypes = [.cellular]
        conn = NWConnection(host: NWEndpoint.Host(host), port: NWEndpoint.Port(rawValue: port)!, using: params)
    }

    func start() {
        conn.stateUpdateHandler = { [weak self] st in self?.onState?(st) }
        conn.start(queue: .main)
        receive()
    }

    func cancel() { onMessage = nil; onState = nil; onClose = nil; conn.cancel() }

    func send(_ payload: Data) {
        var framed = PB(); framed.varint(UInt64(payload.count)); framed.data.append(payload)
        conn.send(content: framed.data, completion: .contentProcessed { _ in })
    }

    private func receive() {
        conn.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, done, err in
            guard let self else { return }
            if let data { self.buffer.append(data); self.drain() }
            if done || err != nil { self.onClose?(); return }
            self.receive()
        }
    }

    private func drain() {
        while true {
            let b = [UInt8](buffer); var i = 0
            guard let l = readVarint(b, &i), b.count >= i + Int(l) else { return }
            let msg = Data(b[i..<i + Int(l)])
            buffer = Data(b[(i + Int(l))...])
            onMessage?(msg)
        }
    }
}
