import Foundation
import Network
import CryptoKit
import SwiftUI
#if os(iOS)
import UIKit
#endif

enum Key: Int {
    case home = 3, back = 4, up = 19, down = 20, left = 21, right = 22, select = 23
    case volUp = 24, volDown = 25, power = 26, menu = 82, playPause = 85, mute = 164, assistant = 219
}

/// Speaks Google's Android TV Remote v2 protocol (ports 6466 remote / 6467 pairing).
final class TVController: ObservableObject {
    @Published var status = "Starting…"
    @Published var connected = false
    @Published var needsCode = false
    @Published var host: String { didSet { UserDefaults.standard.set(host, forKey: "host") } }
    @Published var tvName: String = UserDefaults.standard.string(forKey: "tvName") ?? "TV" { didSet { UserDefaults.standard.set(tvName, forKey: "tvName") } }

    private var remote: TLSLink?
    private var pairLink: TLSLink?
    private var linkConfigured = false
    private var retryWork: DispatchWorkItem?
    private var retryCount = 0
    private var lastHeard = Date.distantPast
    private var attemptStart = Date.distantPast
    private var watchdog: Timer?
    private let pathMonitor = NWPathMonitor(prohibitedInterfaceTypes: [.cellular])
    private var lastPathOK = false
    private let identity = loadIdentity()
    private var paired: Bool {
        get { UserDefaults.standard.bool(forKey: "paired") }
        set { UserDefaults.standard.set(newValue, forKey: "paired") }
    }

    init() {
        host = UserDefaults.standard.string(forKey: "host") ?? ""
        // Reconnect the moment Wi-Fi comes back.
        pathMonitor.pathUpdateHandler = { [weak self] path in
            DispatchQueue.main.async {
                guard let self else { return }
                let ok = path.status == .satisfied
                if ok && !self.lastPathOK && !self.connected { self.retryCount = 0; self.connect() }
                self.lastPathOK = ok
            }
        }
        pathMonitor.start(queue: .main)
        // The TV pings about every 5 s; if it goes quiet the link is dead — reconnect instead of waiting for TCP.
        watchdog = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
            guard let self, self.connected else { return }
            if Date().timeIntervalSince(self.lastHeard) > 8 { self.dropped("no ping") }
        }
    }

    /// Call when the app comes to the foreground: reuse a live link, otherwise reconnect right away.
    func wake() {
        if connected && Date().timeIntervalSince(lastHeard) < 6 { return }
        if !connected && remote != nil && Date().timeIntervalSince(attemptStart) < 2 { return } // already dialing
        retryCount = 0
        connect()
    }

    /// Call when the app goes to the background (iOS would freeze the socket anyway).
    func sleep() {
        retryWork?.cancel()
        remote?.cancel(); remote = nil; connected = false
    }

    // MARK: Remote channel
    func start() { if remote == nil && !host.isEmpty { connect() } }

    /// Switch to a TV found on the network (or typed in). Pairing is per TV, so a new TV pairs again.
    func choose(name: String, host newHost: String) {
        let changed = newHost != host
        tvName = name; host = newHost
        if changed { paired = false; remote?.cancel(); remote = nil; connected = false }
        retryCount = 0; connect()
    }

    func connect() {
        retryWork?.cancel()
        guard let id = identity else { status = "Missing client certificate"; return }
        guard !host.isEmpty else { status = "Choose your TV"; return }
        remote?.cancel(); connected = false; linkConfigured = false
        status = "Connecting to \(host)…"
        attemptStart = Date()
        let link = TLSLink(host: host, port: 6466, identity: id)
        link.onMessage = { [weak self] m in self?.handleRemote(m) }
        link.onState = { [weak self, weak link] st in
            guard let self, let link, link === self.remote else { return }
            switch st {
            case .failed(let e), .waiting(let e): self.dropped("\(e)")
            default: break
            }
        }
        link.onClose = { [weak self, weak link] in
            guard let self, let link, link === self.remote else { return }
            self.dropped("closed")
        }
        remote = link
        link.start()
    }

    private func dropped(_ why: String) {
        let wasConfigured = linkConfigured
        remote?.cancel(); remote = nil; connected = false
        if !wasConfigured && !paired {
            status = "Not paired yet"
            startPairing()
            return
        }
        if !wasConfigured && paired {
            // Cert may have been forgotten by the TV; allow re-pair from settings.
            status = "Can't reach TV — retrying (\(why.prefix(40)))"
        } else {
            status = "Disconnected — retrying…"
        }
        // Retry quickly at first (the TV is usually just finishing waking up), then back off a little.
        let delays: [Double] = [0.2, 0.4, 0.7, 1, 1.5]
        let d = delays[min(retryCount, delays.count - 1)]
        retryCount += 1
        let w = DispatchWorkItem { [weak self] in self?.connect() }
        retryWork = w
        DispatchQueue.main.asyncAfter(deadline: .now() + d, execute: w)
    }

    private func handleRemote(_ m: Data) {
        lastHeard = Date()
        let f = pbParse(m)
        if f.has(1) { // RemoteConfigure from TV -> reply with our device info
            remote?.send(PB.make { $0.msg(1) {
                $0.int(1, 622)
                $0.msg(2) {
                    $0.string(1, deviceName); $0.string(2, "Continuum"); $0.int(3, 1)
                    $0.string(4, "1"); $0.string(5, "atvremote"); $0.string(6, "1.0.0")
                }
            } })
        }
        if f.has(2) { // RemoteSetActive
            remote?.send(PB.make { $0.msg(2) { $0.int(1, 622) } })
            linkConfigured = true; connected = true; paired = true; retryCount = 0
            status = "Connected"
        }
        if let ping = f.sub(8) { // ping -> pong
            let v = pbParse(ping).int(1) ?? 0
            remote?.send(PB.make { $0.msg(9) { $0.int(1, v) } })
        }
        if f.has(40) { linkConfigured = true; connected = true; status = "Connected" } // remote_start
    }

    private var deviceName: String {
        #if os(iOS)
        return UIDevice.current.name
        #else
        return Host.current().localizedName ?? "Mac"
        #endif
    }

    func key(_ k: Key) {
        guard connected, let r = remote else { return }
        r.send(PB.make { $0.msg(10) { $0.int(1, k.rawValue); $0.int(2, 3) } })
        #if os(iOS)
        // No haptics for swipe/scroll moves — only for real button presses.
        if ![.up, .down, .left, .right, .volUp, .volDown].contains(k) {
            UIImpactFeedbackGenerator(style: k == .select ? .medium : .light).impactOccurred()
        }
        #endif
    }

    /// Long press: direction 1 = START_LONG, 2 = END_LONG.
    func longPress(_ k: Key, start: Bool) {
        guard connected, let r = remote else { return }
        r.send(PB.make { $0.msg(10) { $0.int(1, k.rawValue); $0.int(2, start ? 1 : 2) } })
    }

    func launch(_ link: String) {
        guard connected, let r = remote else { return }
        r.send(PB.make { $0.msg(90) { $0.string(1, link) } })
        #if os(iOS)
        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
        #endif
    }

    // MARK: Pairing channel
    func startPairing() {
        guard let id = identity else { return }
        pairLink?.cancel()
        status = "Asking TV to pair…"
        let link = TLSLink(host: host, port: 6467, identity: id)
        link.onState = { [weak self, weak link] st in
            guard let self, let link else { return }
            switch st {
            case .ready:
                link.send(PB.make {
                    $0.int(1, 2); $0.int(2, 200)
                    $0.msg(10) { $0.string(1, "atvremote"); $0.string(2, self.deviceName) }
                })
            case .failed(let e), .waiting(let e):
                self.status = "Pairing connection failed: \(e)"; self.needsCode = false
            default: break
            }
        }
        link.onMessage = { [weak self] m in self?.handlePair(m) }
        pairLink = link
        link.start()
    }

    private func handlePair(_ m: Data) {
        let f = pbParse(m)
        if let st = f.int(2), st != 200 {
            status = st == 402 ? "Wrong code — try again" : "Pairing error \(st)"
            if st != 402 { needsCode = false }
            return
        }
        guard let p = pairLink else { return }
        if f.has(11) { // PairingRequestAck -> PairingOption (hex, 6 symbols, input role)
            p.send(PB.make {
                $0.int(1, 2); $0.int(2, 200)
                $0.msg(20) { $0.msg(1) { $0.int(1, 3); $0.int(2, 6) }; $0.int(3, 1) }
            })
        } else if f.has(20) { // PairingOption from TV -> PairingConfiguration
            p.send(PB.make {
                $0.int(1, 2); $0.int(2, 200)
                $0.msg(30) { $0.msg(1) { $0.int(1, 3); $0.int(2, 6) }; $0.int(2, 1) }
            })
        } else if f.has(31) { // config ack -> TV is showing the code
            status = "Enter the code shown on your TV"
            needsCode = true
        } else if f.has(41) { // secret ack -> paired!
            needsCode = false; paired = true
            status = "Paired!"
            p.cancel(); pairLink = nil
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { self.connect() }
        }
    }

    func submitCode(_ raw: String) {
        let code = raw.uppercased().filter { "0123456789ABCDEF".contains($0) }
        guard code.count == 6, let id = identity, let client = clientKeyParts(id),
              let server = pairLink?.box.serverKey, let p = pairLink else {
            status = "Enter all 6 characters"; return
        }
        var bytes = Data(); var s = code.dropFirst(2)
        while !s.isEmpty { bytes.append(UInt8(s.prefix(2), radix: 16)!); s = s.dropFirst(2) }
        var h = SHA256()
        h.update(data: client.0); h.update(data: client.1)
        h.update(data: server.0); h.update(data: server.1)
        h.update(data: bytes)
        let digest = Data(h.finalize())
        guard digest.first == UInt8(code.prefix(2), radix: 16) else { status = "That code doesn't match — check the TV"; return }
        status = "Pairing…"
        p.send(PB.make { $0.int(1, 2); $0.int(2, 200); $0.msg(40) { $0.bytes(1, digest) } })
    }

    func repair() { paired = false; remote?.cancel(); remote = nil; connected = false; startPairing() }
    func cancelPairing() { pairLink?.cancel(); pairLink = nil; needsCode = false; status = "Pairing cancelled" }
}
