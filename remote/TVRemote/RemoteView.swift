import SwiftUI
#if os(iOS)
import MediaPlayer
import AVFoundation
#endif

// MARK: - Shared styling

private let keyFill = LinearGradient(colors: [Color(white: 0.16), Color(white: 0.09)], startPoint: .top, endPoint: .bottom)
private let keyStroke = LinearGradient(colors: [Color.white.opacity(0.22), Color.white.opacity(0.04)], startPoint: .top, endPoint: .bottom)

struct PressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.93 : 1)
            .brightness(configuration.isPressed ? 0.06 : 0)
            .animation(.easeOut(duration: 0.12), value: configuration.isPressed)
    }
}

struct CircleKey: View {
    let symbol: String
    var size: CGFloat
    var weight: Font.Weight = .regular
    var dim = false
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: size * 0.34, weight: weight))
                .foregroundStyle(Color.white.opacity(dim ? 0.45 : 0.85))
                .frame(width: size, height: size)
                .background(Circle().fill(keyFill))
                .overlay(Circle().stroke(keyStroke, lineWidth: 1))
                .contentShape(Circle())
        }
        .buttonStyle(PressStyle())
    }
}

// MARK: - Touch surface (Apple TV Remote–style tracking)

/// Mirrors Apple TV's "Touch Surface Tracking" setting. Distances are finger travel (points) per focus move.
enum Tracking: String, CaseIterable, Identifiable {
    case slow = "Slow", medium = "Medium", fast = "Fast"
    var id: String { rawValue }
    var step: CGFloat { switch self { case .slow: return 110; case .medium: return 80; case .fast: return 56 } }
}

struct TouchSurface: View {
    @EnvironmentObject var tv: TVController
    @AppStorage("tracking") private var trackingRaw = Tracking.medium.rawValue
    @State private var touch: CGPoint? = nil
    @State private var anchor: CGSize = .zero
    @State private var axis: Int = 0          // 0 none, 1 horizontal, 2 vertical
    @State private var moves = 0
    @State private var startTime = Date()
    @State private var pulse = false
    @State private var holdWork: DispatchWorkItem?
    @State private var holding = false

    private var step: CGFloat { (Tracking(rawValue: trackingRaw) ?? .medium).step }
    private let deadZone: CGFloat = 22        // ignore resting-thumb jitter

    var body: some View {
        GeometryReader { geo in
            ZStack {
                RoundedRectangle(cornerRadius: 44, style: .continuous)
                    .fill(Color(white: 0.11))
                    .overlay(RoundedRectangle(cornerRadius: 44, style: .continuous).stroke(Color.white.opacity(0.05), lineWidth: 1))

                if let p = touch {
                    Circle()
                        .fill(RadialGradient(colors: [Color.white.opacity(holding ? 0.28 : 0.16), .clear], center: .center, startRadius: 0, endRadius: 70))
                        .frame(width: 140, height: 140)
                        .position(p)
                        .transition(.opacity)
                }

                if !tv.connected && !tv.suggestPairing {
                    VStack(spacing: 14) {
                        ProgressView().controlSize(.large).tint(.gray)
                        Text(tv.needsCode ? "Enter the TV code" : "Searching…")
                            .font(.system(size: 13, weight: .semibold)).tracking(1)
                            .foregroundStyle(Color.white.opacity(0.35))
                    }
                }
            }
            .scaleEffect(pulse ? 0.985 : 1)
            .contentShape(RoundedRectangle(cornerRadius: 44, style: .continuous))
            .gesture(
                DragGesture(minimumDistance: 0, coordinateSpace: .local)
                    .onChanged { v in
                        if touch == nil { began() }
                        withAnimation(.easeOut(duration: 0.08)) { touch = v.location }
                        track(v.translation)
                    }
                    .onEnded { v in ended(v) }
            )
            .frame(width: geo.size.width, height: geo.size.height)
            .overlay {
                if tv.suggestPairing {
                    VStack(spacing: 12) {
                        Text("TV closed the connection").font(.subheadline)
                        Button("Pair again") { tv.repair() }.buttonStyle(.borderedProminent)
                    }
                }
            }
        }
    }

    private func began() {
        startTime = Date(); moves = 0; axis = 0; anchor = .zero; holding = false
        // Touch-and-hold (no movement) = long-press select, like Apple's "touch and hold the Touch area".
        let w = DispatchWorkItem {
            guard axis == 0 else { return }
            holding = true
            tv.longPress(.select, start: true)
            #if os(iOS)
            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
            #endif
        }
        holdWork = w
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.55, execute: w)
    }

    private func ended(_ v: DragGesture.Value) {
        holdWork?.cancel()
        let travel = hypot(v.translation.width, v.translation.height)
        let dt = Date().timeIntervalSince(startTime)
        if holding {
            tv.longPress(.select, start: false)
        } else if axis == 0 && travel < 12 && dt < 0.45 {
            tv.key(.select)                                   // tap
            withAnimation(.easeOut(duration: 0.08)) { pulse = true }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.12) { withAnimation(.spring(response: 0.25)) { pulse = false } }
        } else if moves == 0 && travel >= 30 && dt < 0.5 {
            send(direction(v.translation))                    // short quick swipe = exactly one move
        } else if moves > 0 {
            flick(v)
        }
        withAnimation(.easeOut(duration: 0.25)) { touch = nil }
        anchor = .zero; axis = 0; moves = 0; holding = false
    }

    private func direction(_ t: CGSize) -> Key {
        abs(t.width) >= abs(t.height) ? (t.width > 0 ? .right : .left) : (t.height > 0 ? .down : .up)
    }

    private func send(_ k: Key) { tv.key(k); moves += 1 }

    /// One focus move per `step` of travel after a dead zone; axis stays locked for the whole swipe.
    private func track(_ t: CGSize) {
        if holding { return }
        if axis == 0 {
            guard abs(t.width) > deadZone || abs(t.height) > deadZone else { return }
            holdWork?.cancel()
            axis = abs(t.width) >= abs(t.height) ? 1 : 2
            // first move happens half a step after the dead zone, so short deliberate swipes feel responsive
            anchor = CGSize(width: t.width > 0 ? -step / 2 + deadZone : step / 2 - deadZone,
                            height: t.height > 0 ? -step / 2 + deadZone : step / 2 - deadZone)
        }
        if axis == 1 {
            var d = t.width - anchor.width
            while abs(d) >= step { send(d > 0 ? .right : .left); anchor.width += d > 0 ? step : -step; d = t.width - anchor.width }
        } else {
            var d = t.height - anchor.height
            while abs(d) >= step { send(d > 0 ? .down : .up); anchor.height += d > 0 ? step : -step; d = t.height - anchor.height }
        }
    }

    /// Only a genuinely fast flick coasts a little further (max 3 extra).
    private func flick(_ v: DragGesture.Value) {
        let extra = axis == 1 ? v.predictedEndTranslation.width - v.translation.width
                              : v.predictedEndTranslation.height - v.translation.height
        guard abs(extra) > step * 1.5 else { return }
        let n = min(Int(abs(extra) / (step * 1.5)), 3)
        let k: Key = axis == 1 ? (extra > 0 ? .right : .left) : (extra > 0 ? .down : .up)
        for i in 0..<n {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.11 * Double(i + 1)) { tv.key(k) }
        }
    }
}

// MARK: - iPhone volume buttons → TV volume

#if os(iOS)
struct HiddenVolumeView: UIViewRepresentable {
    let view: MPVolumeView
    func makeUIView(context: Context) -> MPVolumeView { view.alpha = 0.01; return view }
    func updateUIView(_ uiView: MPVolumeView, context: Context) {}
}

final class VolumeButtons: ObservableObject {
    let volumeView = MPVolumeView(frame: CGRect(x: -100, y: -100, width: 1, height: 1))
    var onPress: ((Bool) -> Void)?
    private var obs: NSKeyValueObservation?
    private var restoreTarget: Float?
    private var original: Float = 0
    private var generation = 0
    private var active = false

    func setEnabled(_ enabled: Bool) {
        let session = AVAudioSession.sharedInstance()
        if !enabled {
            guard active else { return }
            active = false
            let wasObserving = obs != nil
            generation += 1
            obs?.invalidate()
            obs = nil
            restoreTarget = nil
            if wasObserving && abs(session.outputVolume - original) > 0.001 { setVolume(original) }
            try? session.setActive(false, options: .notifyOthersOnDeactivation)
            return
        }
        guard !active else { return }
        do {
            try session.setCategory(.ambient)
            try session.setActive(true)
        } catch { return }
        active = true
        let token = generation
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { [weak self] in
            guard let self, self.active, self.generation == token else { return }
            self.observe(session, token: token)
        }
    }

    private func observe(_ session: AVAudioSession, token: Int) {
        original = session.outputVolume
        let baseline = min(max(original, 0.0625), 0.9375)
        obs = session.observe(\.outputVolume, options: [.new, .old]) { [weak self] _, change in
            guard let new = change.newValue, let old = change.oldValue, new != old else { return }
            DispatchQueue.main.async {
                guard let self, self.generation == token else { return }
                if let expected = self.restoreTarget, abs(new - expected) < 0.01 {
                    self.restoreTarget = nil
                    return
                }
                self.onPress?(new > old)
                self.setVolume(baseline)
            }
        }
        if baseline != original { setVolume(baseline) }
    }

    private func setVolume(_ value: Float) {
        guard let slider = volumeView.subviews.compactMap({ $0 as? UISlider }).first else { return }
        restoreTarget = value
        slider.setValue(value, animated: false)
        slider.sendActions(for: .touchUpInside)
    }
}
#endif

// MARK: - Main screen

struct RemoteView: View {
    @EnvironmentObject var tv: TVController
    @State private var showSettings = false
    #if os(iOS)
    @Environment(\.scenePhase) private var phase
    @StateObject private var volume = VolumeButtons()
    private var handlesVolume: Bool {
        phase == .active && tv.connected && !showSettings && !tv.needsCode
    }
    #endif

    var body: some View {
        GeometryReader { geo in
            let w = min(geo.size.width, 500, max(280, geo.size.height * 0.78))
            let gap: CGFloat = geo.size.height < 560 ? 8 : 18
            VStack(spacing: 0) {
                topBar(width: w)
                    .padding(.top, 8)
                TouchSurface()
                    .padding(.top, gap)
                volumeBar
                    .padding(.top, gap)
                bottomBar(width: w)
                    .padding(.top, gap)
                    .padding(.bottom, gap)
            }
            .padding(.horizontal, 18)
            .frame(width: w)
            .frame(width: geo.size.width, height: geo.size.height)
        }
        .background(Color.black.ignoresSafeArea())
        #if os(iOS)
        .background(HiddenVolumeView(view: volume.volumeView).frame(width: 1, height: 1))
        .onAppear {
            volume.onPress = { up in tv.key(up ? .volUp : .volDown) }
            volume.setEnabled(handlesVolume)
        }
        .onChange(of: handlesVolume) { volume.setEnabled($0) }
        .onDisappear { volume.setEnabled(false) }
        #endif
        #if os(macOS)
        .background(keyboardShortcuts)
        .frame(minWidth: 340, idealWidth: 420, maxWidth: 560, minHeight: 560, idealHeight: 760)
        #endif
        .sheet(isPresented: $showSettings) { SettingsView().environmentObject(tv) }
        .sheet(isPresented: $tv.needsCode) { CodeEntryView().environmentObject(tv) }
        .onAppear { tv.start(); if tv.host.isEmpty { showSettings = true } }
    }

    private func topBar(width: CGFloat) -> some View {
        let small = min(80, (width - 36) * 0.21)
        return HStack(spacing: 0) {
            CircleKey(symbol: "speaker.slash", size: small, dim: false) { tv.key(.mute) }
                .accessibilityLabel(tv.volume?.muted == true ? "Unmute TV" : "Mute TV")
            Spacer(minLength: 12)
            Button { showSettings = true } label: {
                HStack(spacing: 10) {
                    if tv.connected { Circle().fill(Color.green).frame(width: 7, height: 7) }
                    Text(tv.connected ? tv.tvName : "Choose a TV")
                        .font(.system(size: 23, weight: .semibold))
                        .foregroundStyle(.white)
                        .lineLimit(1)
                    Image(systemName: "chevron.right")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(Color.white.opacity(0.45))
                }
                .frame(maxWidth: .infinity)
                .frame(height: small)
                .background(Capsule().fill(keyFill))
                .overlay(Capsule().stroke(keyStroke, lineWidth: 1))
                .contentShape(Capsule())
            }
            .buttonStyle(PressStyle())
            Spacer(minLength: 12)
            CircleKey(symbol: "power", size: small, weight: .medium, dim: true) { tv.key(.power) }
        }
    }

    private var volumeBar: some View {
        HStack(spacing: 0) {
            volumeButton(.volDown)
            HStack(spacing: 8) {
                Image(systemName: tv.volume?.muted == true ? "speaker.slash.fill" : "speaker.wave.2.fill")
                Text(tv.volume.map { $0.muted ? "Muted" : "\($0.level) / \($0.maximum)" } ?? "Volume")
                    .monospacedDigit()
            }
            .font(.system(size: 16, weight: .semibold))
            .foregroundStyle(.white.opacity(0.75))
            .frame(width: 122)
            .accessibilityElement(children: .combine)
            volumeButton(.volUp)
        }
        .background(Capsule().fill(keyFill))
        .overlay(Capsule().stroke(keyStroke, lineWidth: 1).allowsHitTesting(false))
        .disabled(!tv.connected)
        .opacity(tv.connected ? 1 : 0.55)
    }

    @ViewBuilder
    private func volumeButton(_ key: Key) -> some View {
        let button = Button { tv.key(key) } label: {
            Image(systemName: key == .volUp ? "plus" : "minus")
                .font(.system(size: 24, weight: .medium))
                .foregroundStyle(.white)
                .frame(maxWidth: .infinity, minHeight: 56)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(key == .volUp ? "TV volume up" : "TV volume down")
        if #available(iOS 17, macOS 14, *) {
            button.buttonRepeatBehavior(.enabled)
        } else {
            button
        }
    }

    private func bottomBar(width: CGFloat) -> some View {
        let avail = width - 36
        let side = min(124, avail * 0.31), mid = min(156, avail * 0.375)
        return HStack {
            CircleKey(symbol: "playpause", size: side) { tv.key(.playPause) }
            Spacer()
            CircleKey(symbol: "chevron.left", size: mid, weight: .light) { tv.key(.back) }
            Spacer()
            CircleKey(symbol: "tv", size: side) { tv.key(.home) }
        }
    }

    #if os(macOS)
    private var keyboardShortcuts: some View {
        Group {
            Button("") { tv.key(.up) }.keyboardShortcut(.upArrow, modifiers: [])
            Button("") { tv.key(.down) }.keyboardShortcut(.downArrow, modifiers: [])
            Button("") { tv.key(.left) }.keyboardShortcut(.leftArrow, modifiers: [])
            Button("") { tv.key(.right) }.keyboardShortcut(.rightArrow, modifiers: [])
            Button("") { tv.key(.select) }.keyboardShortcut(.return, modifiers: [])
            Button("") { tv.key(.back) }.keyboardShortcut(.escape, modifiers: [])
            Button("") { tv.key(.back) }.keyboardShortcut(.delete, modifiers: [])
            Button("") { tv.key(.playPause) }.keyboardShortcut(.space, modifiers: [])
            Button("") { tv.key(.home) }.keyboardShortcut("h", modifiers: [])
            Button("") { tv.key(.volUp) }.keyboardShortcut("=", modifiers: [])
            Button("") { tv.key(.volDown) }.keyboardShortcut("-", modifiers: [])
            Button("") { tv.key(.mute) }.keyboardShortcut("m", modifiers: [])
        }
        .opacity(0).frame(width: 0, height: 0).allowsHitTesting(false)
    }
    #endif
}

// MARK: - Sheets

struct CodeEntryView: View {
    @EnvironmentObject var tv: TVController
    @State private var code = ""
    var body: some View {
        VStack(spacing: 18) {
            Image(systemName: "tv").font(.system(size: 40))
            Text("Pair with your TV").font(.title2.bold())
            Text("Type the 6-character code showing on the TV.").foregroundStyle(.secondary).multilineTextAlignment(.center)
            TextField("ABC123", text: $code)
                .font(.system(size: 30, weight: .semibold, design: .monospaced))
                .multilineTextAlignment(.center)
                .textFieldStyle(.roundedBorder)
                .frame(width: 200)
                #if os(iOS)
                .textInputAutocapitalization(.characters)
                .autocorrectionDisabled()
                #endif
                .onSubmit { tv.submitCode(code) }
            Text(tv.status).font(.footnote).foregroundStyle(.secondary)
            HStack {
                Button("Cancel") { tv.cancelPairing() }
                Button("Pair") { tv.submitCode(code) }.buttonStyle(.borderedProminent).disabled(code.count < 6)
            }
        }
        .padding(32)
        .frame(minWidth: 320)
    }
}

struct SettingsView: View {
    @EnvironmentObject var tv: TVController
    @Environment(\.dismiss) var dismiss
    @AppStorage("tracking") private var trackingRaw = Tracking.medium.rawValue
    @StateObject private var finder = TVDiscovery()
    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("TV").font(.title2.bold())
            VStack(alignment: .leading, spacing: 8) {
                Text("TVs on this Wi-Fi").font(.subheadline.weight(.semibold))
                if finder.tvs.isEmpty {
                    HStack(spacing: 8) { ProgressView().controlSize(.small); Text("Looking for TVs…").font(.footnote).foregroundStyle(.secondary) }
                }
                ForEach(finder.tvs) { t in
                    Button { dismiss(); tv.choose(name: t.name, host: t.host) } label: {
                        HStack {
                            Image(systemName: "tv")
                            Text(t.name)
                            Spacer()
                            if t.host == tv.host { Image(systemName: "checkmark").foregroundStyle(.tint) }
                        }.contentShape(Rectangle())
                    }.buttonStyle(.plain)
                }
            }
            .onAppear { finder.start() }
            .onDisappear { finder.stop() }
            HStack {
                Circle().fill(tv.connected ? Color.green : Color.orange).frame(width: 8, height: 8)
                Text(tv.status).font(.footnote).foregroundStyle(.secondary)
            }
            TextField("TV name", text: $tv.tvName).textFieldStyle(.roundedBorder)
            TextField("TV IP address", text: $tv.host).textFieldStyle(.roundedBorder)
            VStack(alignment: .leading, spacing: 6) {
                Text("Touch surface tracking").font(.subheadline.weight(.semibold))
                Picker("Tracking", selection: $trackingRaw) {
                    ForEach(Tracking.allCases) { Text($0.rawValue).tag($0.rawValue) }
                }.pickerStyle(.segmented).labelsHidden()
            }
            HStack {
                Button("Reconnect") { tv.connect(); dismiss() }
                Button("Pair again") { dismiss(); tv.repair() }
                Spacer()
                Button("Done") { dismiss() }.buttonStyle(.borderedProminent)
            }
        }
        .padding(28)
        .frame(minWidth: 340)
        .presentationDetents([.medium])
    }
}
