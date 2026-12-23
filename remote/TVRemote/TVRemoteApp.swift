import SwiftUI

@main
struct TVRemoteApp: App {
    @StateObject private var tv = TVController()
    @Environment(\.scenePhase) private var phase
    var body: some Scene {
        WindowGroup {
            RemoteView()
                .environmentObject(tv)
                .preferredColorScheme(.dark)
                .onChange(of: phase) { p in
                    switch p {
                    case .active: tv.wake()
                    #if os(iOS)
                    case .background: tv.sleep()
                    #endif
                    default: break
                    }
                }
        }
        #if os(macOS)
        .defaultSize(width: 420, height: 760)
        .windowResizability(.contentMinSize)
        #endif
    }
}
