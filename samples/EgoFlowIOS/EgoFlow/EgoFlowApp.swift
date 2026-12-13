import AVFoundation
import SwiftUI
import CaptureCore

@main
struct EgoFlowApp: App {
    private let sources = Result { try CaptureRegistry(linkedProviders()) }
    @StateObject private var recorder = Recorder()
    @Environment(\.scenePhase) private var scene
    @State private var address = UserDefaults.standard.string(forKey: "server") ?? ""
    @State private var user = ""
    @State private var password = ""
    @State private var api: API?
    @State private var busy = false
    @State private var error = ""

    var body: some Scene {
        WindowGroup {
            Group {
                switch sources {
                case .failure(let error):
                    ContentUnavailableView("Camera setup failed", systemImage: "camera",
                                           description: Text(error.localizedDescription))
                case .success(let registry):
                    if let api {
                        Studio(api: api, registry: registry, recorder: recorder) {
                            self.api = nil
                            recorder.status = ""
                        }
                    } else {
                        login
                    }
                }
            }
            .tint(.flow)
            .onOpenURL { url in
                if case .success(let registry) = sources { Task { await registry.handle(url) } }
            }
            .onChange(of: scene) { _, phase in
                if phase == .background { recorder.backgrounded() }
            }
        }
    }

    private var login: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                HStack(spacing: 12) {
                    Image(uiImage: UIImage(named: "AppIcon60x60") ?? UIImage(systemName: "eyeglasses")!)
                        .resizable().scaledToFit().frame(width: 64, height: 64)
                        .clipShape(.rect(cornerRadius: 16))
                    Text("EgoFlow").font(.system(size: 35, weight: .bold, design: .rounded))
                }.padding(.bottom, 28)
                Text("Connect to your server").font(.title2.bold())
                VStack(spacing: 0) {
                    TextField("https://your-server", text: $address)
                        .keyboardType(.URL).textContentType(.URL).field("server.rack")
                    Divider()
                    TextField("User ID", text: $user).textContentType(.username).field("person")
                    Divider()
                    SecureField("Password", text: $password).textContentType(.password).field("lock")
                }.textInputAutocapitalization(.never).autocorrectionDisabled()
                    .background(Color(uiColor: .secondarySystemGroupedBackground), in: .rect(cornerRadius: 18))
                if address.lowercased().hasPrefix("http://") {
                    Label("HTTP sends credentials and video without encryption. Use only on a trusted network.",
                          systemImage: "exclamationmark.triangle").font(.footnote)
                }
                if !error.isEmpty { Text(error).foregroundStyle(.red).font(.callout) }
                Button {
                    busy = true
                    error = ""
                    Task {
                        defer { busy = false }
                        do {
                            let client = try API(address: address, user: user, password: password)
                            try await client.login()
                            password = ""
                            UserDefaults.standard.set(client.server.absoluteString, forKey: "server")
                            api = client
                        } catch { self.error = error.localizedDescription }
                    }
                } label: {
                    HStack {
                        if busy { ProgressView().tint(.white) }
                        Text(busy ? "Connecting…" : "Sign in").font(.headline)
                        if !busy { Image(systemName: "arrow.right") }
                    }.frame(maxWidth: .infinity).padding(.vertical, 7)
                }.buttonStyle(.borderedProminent).buttonBorderShape(.roundedRectangle(radius: 16))
                    .disabled(busy || user.isEmpty || password.isEmpty || address.isEmpty)
                Text("Use your EgoFlow account. Choose a camera after signing in.")
                    .font(.footnote).foregroundStyle(.secondary)
            }.padding(26).padding(.top, 60).frame(maxWidth: 500)
        }.frame(maxWidth: .infinity)
            .background(LinearGradient(colors: [Color.teal.opacity(0.12), .clear],
                                       startPoint: .topLeading, endPoint: .bottomTrailing)
                .background(Color(uiColor: .systemGroupedBackground)).ignoresSafeArea())
    }
}

private extension Color {
    static let flow = Color(red: 0, green: 0.48, blue: 0.69)
}

private extension View {
    func field(_ icon: String) -> some View {
        HStack(spacing: 12) {
            Image(systemName: icon).foregroundStyle(.secondary).frame(width: 24)
            self
        }.padding(17)
    }
}

struct Studio: View {
    let api: API
    let registry: CaptureRegistry
    @ObservedObject var recorder: Recorder
    let logout: () -> Void
    @State private var repos: [Repository] = []
    @State private var selected = ""
    @State private var sourceID: String?
    @State private var live = false
    @State private var secure = false
    @State private var quality = Quality.medium
    @State private var codec = Encoding.avc
    @State private var loading = false
    @State private var confirmDisconnect = false
    @State private var repoError = ""

    private var provider: any CaptureProvider {
        sourceID.flatMap { registry[$0] } ?? registry.primary
    }

    private var camera: CaptureDescriptor { provider.descriptor }

    private var canStart: Bool {
        !loading && !selected.isEmpty && provider.status.canStart && codec.isSupported(by: camera, live: live)
    }

    private var effectiveQuality: Quality {
        camera.qualities.contains(quality) ? quality : (camera.qualities.first ?? .medium)
    }

    private var sourcePicker: some View {
        let selection = Binding(get: { camera.id }, set: { id in
            guard let next = registry[id] else { return }
            if !codec.isSupported(by: next.descriptor, live: live) { codec = .avc }
            sourceID = id
        })
        let status = provider.status
        let picker = Picker("Camera", selection: selection) {
            ForEach(registry.providers, id: \.descriptor.id) { source in
                Label(source.descriptor.name, systemImage: source.descriptor.icon).tag(source.descriptor.id)
            }
        }
        return Section {
            if registry.providers.count <= 2 { picker.pickerStyle(.segmented) }
            else { picker.pickerStyle(.menu) }
            switch status.setup {
            case .unavailable: Text("Camera unavailable").foregroundStyle(.secondary)
            case .needsSetup:
                if let label = camera.setupLabel {
                    Button(label) { [provider] in Task { await provider.setConnected(true) } }
                }
            case .connecting: ProgressView("Connecting…")
            case .ready:
                if camera.setupLabel != nil || !status.available {
                    Label(status.available ? "\(camera.name) connected" : "Waiting for \(camera.name)",
                          systemImage: status.available ? "checkmark.circle.fill" : "clock")
                        .foregroundStyle(status.available ? Color.green : Color.secondary)
                }
                if camera.setupLabel != nil {
                    Button("Disconnect", role: .destructive) { confirmDisconnect = true }
                }
            }
            if let notice = status.notice { Text(notice).foregroundStyle(.red).font(.callout) }
        } header: { Text("Source") }
    }

    var body: some View {
        NavigationStack {
            if recorder.phase == .idle {
                Form {
                    sourcePicker
                    Section {
                        if repos.isEmpty {
                            Text(loading ? "Loading…" : "Create or join a writable repository in the dashboard, then refresh.")
                                .foregroundStyle(.secondary)
                        } else {
                            Picker("Save to", selection: $selected) {
                                ForEach(repos) { Text($0.name).tag($0.id) }
                            }
                        }
                        if !repoError.isEmpty { Text(repoError).foregroundStyle(.red).font(.callout) }
                        Button("Refresh repositories", systemImage: "arrow.clockwise") {
                            Task { await reload() }
                        }.disabled(loading)
                    } header: { Text("Repository") }
                    Section {
                        Toggle("Enable Live Streaming", isOn: $live)
                        if live {
                            Toggle("Use RTMPS", isOn: $secure)
                            if !secure {
                                Label("RTMP sends video and the publish ticket without encryption.",
                                      systemImage: "exclamationmark.triangle").font(.footnote)
                            }
                        }
                        if camera.qualities.count > 1 {
                            Picker("Video quality", selection: Binding(get: { effectiveQuality }, set: { quality = $0 })) {
                                ForEach(camera.qualities, id: \.self) { Text($0.rawValue) }
                            }
                        }
                        Picker("Video codec", selection: $codec) {
                            ForEach(Encoding.allCases.filter { $0.isSupported(by: camera, live: live) },
                                    id: \.self) { Text($0.rawValue) }
                        }
                    } header: { Text("Video") } footer: {
                        Text(live ? "Stream to the dashboard and save a recording. Video only."
                             : "Upload video over HTTP as you record. Playback is available after processing.")
                    }
                    if !recorder.status.isEmpty { Section { Text(recorder.status).font(.callout) } }
                    Section {
                        LabeledContent("Server", value: api.server.host ?? "")
                        Button("Sign out", role: .destructive, action: logout)
                    }
                }
                .navigationTitle("Record")
                .safeAreaInset(edge: .bottom) {
                    Button {
                        Task {
                            await recorder.record(api: api, repository: selected, provider: provider,
                                                  live: live, secure: secure, codec: codec, quality: effectiveQuality)
                        }
                    } label: {
                        Label(live ? "Start live stream" : "Start recording", systemImage: "record.circle")
                            .font(.headline).padding(6).frame(maxWidth: .infinity)
                    }.buttonStyle(.borderedProminent).disabled(!canStart)
                        .padding().background(.ultraThinMaterial)
                }
                .task { if repos.isEmpty { await reload() } }
                .onChange(of: live) { _, value in
                    if !value && codec == .passthrough { codec = .avc }
                }
                .confirmationDialog("Disconnect \(camera.name)?", isPresented: $confirmDisconnect) {
                    Button("Disconnect", role: .destructive) { [provider] in Task { await provider.setConnected(false) } }
                }
            } else {
                capture
            }
        }
    }

    private func reload() async {
        loading = true
        defer { loading = false }
        do {
            repos = try await api.repositories()
            if !repos.contains(where: { $0.id == selected }) { selected = repos.first?.id ?? "" }
            repoError = ""
        } catch { repoError = error.localizedDescription }
    }

    private var capture: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            Preview(layer: recorder.preview)
            VStack(spacing: 14) {
                HStack {
                    Circle().fill(.red).frame(width: 10, height: 10)
                    Text(recorder.phase.rawValue).bold()
                    Spacer()
                    if let start = recorder.started { Text(start, style: .timer).monospacedDigit() }
                }.padding().background(.black.opacity(0.65), in: Capsule())
                Spacer()
                if recorder.started == nil || recorder.phase == .finishing { ProgressView().tint(.white) }
                Spacer()
                Text(recorder.stats).font(.caption.monospacedDigit())
                if let notice = recorder.notice { Text(notice).font(.callout) }
                HStack(spacing: 30) {
                    if camera.supportsPhoto {
                        Button { recorder.takePhoto() } label: {
                            Image(systemName: "camera.fill").font(.title2)
                        }.disabled(recorder.started == nil).accessibilityLabel("Take photo")
                    }
                    Button { recorder.stop() } label: {
                        Label("Stop", systemImage: "stop.fill").font(.headline).padding()
                            .background(.red, in: Capsule())
                    }
                }.disabled(recorder.phase == .finishing)
            }.padding().foregroundStyle(.white)
        }.sheet(isPresented: Binding(get: { recorder.image != nil }, set: { if !$0 { recorder.image = nil } })) {
            if let image = recorder.image { SharePhoto(image: image) }
        }
    }
}

private struct SharePhoto: UIViewControllerRepresentable {
    let image: UIImage
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: [image], applicationActivities: nil)
    }
    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

private struct Preview: UIViewRepresentable {
    let layer: AVSampleBufferDisplayLayer
    final class Viewport: UIView {
        override func layoutSubviews() {
            super.layoutSubviews()
            layer.sublayers?.first?.frame = bounds
        }
    }
    func makeUIView(context: Context) -> Viewport {
        let view = Viewport()
        layer.videoGravity = .resizeAspect
        view.layer.addSublayer(layer)
        return view
    }
    func updateUIView(_ view: Viewport, context: Context) {}
}
