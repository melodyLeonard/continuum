import Foundation
import Network

/// Finds Android / Google TVs on the local network. Every TV with Google's remote service
/// advertises `_androidtvremote2._tcp` over Bonjour, so no IP address has to be typed in.
final class TVDiscovery: ObservableObject {
    struct Found: Identifiable, Hashable { let id: String; let name: String; let host: String }
    @Published private(set) var tvs: [Found] = []
    private var browser: NWBrowser?
    private var resolving: [String: NWConnection] = [:]

    func start() {
        guard browser == nil else { return }
        let b = NWBrowser(for: .bonjour(type: "_androidtvremote2._tcp", domain: nil), using: .tcp)
        b.browseResultsChangedHandler = { [weak self] results, _ in
            DispatchQueue.main.async { self?.update(results) }
        }
        b.start(queue: .main)
        browser = b
    }

    func stop() { browser?.cancel(); browser = nil; resolving.values.forEach { $0.cancel() }; resolving = [:] }

    private func update(_ results: Set<NWBrowser.Result>) {
        let names = Set(results.compactMap { r -> String? in
            if case let .service(name, _, _, _) = r.endpoint { return name }; return nil })
        tvs.removeAll { !names.contains($0.id) }
        for r in results {
            guard case let .service(name, _, _, _) = r.endpoint,
                  !tvs.contains(where: { $0.id == name }), resolving[name] == nil else { continue }
            // Resolve the service to an IP by opening a TCP connection to it, then read the peer address.
            let c = NWConnection(to: r.endpoint, using: .tcp)
            resolving[name] = c
            c.stateUpdateHandler = { [weak self, weak c] st in
                guard let self, let c else { return }
                switch st {
                case .ready:
                    if case let .hostPort(host, _) = c.currentPath?.remoteEndpoint {
                        var h = "\(host)"
                        if let pct = h.firstIndex(of: "%") { h = String(h[..<pct]) }   // drop IPv6 zone
                        DispatchQueue.main.async {
                            if !self.tvs.contains(where: { $0.id == name }) {
                                self.tvs.append(Found(id: name, name: name, host: h))
                                self.tvs.sort { $0.name < $1.name }
                            }
                        }
                    }
                    c.cancel(); DispatchQueue.main.async { self.resolving[name] = nil }
                case .failed, .cancelled:
                    DispatchQueue.main.async { self.resolving[name] = nil }
                default: break
                }
            }
            c.start(queue: .main)
        }
    }
}
