import AVFoundation
import SwiftUI
import CaptureCore

extension Encoding {
    func isSupported(by device: CaptureDescriptor, live: Bool) -> Bool {
        self != .passthrough || (live && device.directHEVC)
    }
}

enum Phase: String {
    case idle = "Ready", preparing = "Preparing", connecting = "Connecting"
    case recording = "Recording", live = "Live", paused = "Paused", finishing = "Finishing"
}

@MainActor
final class Recorder: ObservableObject {
    @Published var phase = Phase.idle
    @Published var status = ""
    @Published var started: Date?
    @Published var image: UIImage?
    @Published var stats = ""
    let preview = AVSampleBufferDisplayLayer()
    @Published private(set) var notice: String?
    private var session: (any CaptureSession)?
    private var runID: UUID?
    private var end: Frames.Continuation?
    private var watchdog: Task<Void, Never>?
    private var background = UIBackgroundTaskIdentifier.invalid
    private var stopRequested = false

    func stop() {
        guard phase != .idle && phase != .finishing else { return }
        stopRequested = true
        phase = .finishing
        end?.finish()
    }

    func backgrounded() {
        // A provider may open another app for a permission prompt.
        guard phase != .idle, phase != .preparing, background == .invalid else { return }
        background = UIApplication.shared.beginBackgroundTask(withName: "Finish EgoFlow recording") { [weak self] in
            Task { @MainActor in self?.endBackground() }
        }
        stop()
    }

    private func endBackground() {
        guard background != .invalid else { return }
        UIApplication.shared.endBackgroundTask(background)
        background = .invalid
    }

    func takePhoto() { session?.takePhoto() }

    private func receive(_ event: CaptureEvent, run: UUID) {
        guard runID == run, !stopRequested else { return }
        switch event {
        case .paused: phase = .paused
        case .resumed: break // Wait for the next delivered frame before changing the indicator.
        case .photo(let photo): image = photo
        case .notice(let message): notice = message
        }
    }

    func record(api: API, repository: String, provider: any CaptureProvider, live: Bool, secure: Bool,
                codec: Encoding, quality: Quality) async {
        guard phase == .idle else { return }
        stopRequested = false
        phase = .preparing
        status = ""
        stats = ""
        started = nil
        image = nil
        notice = nil
        let run = UUID()
        runID = run
        var transport: Transport?
        var problem: Error?
        let (frames, output) = Frames.makeStream(bufferingPolicy: .bufferingNewest(6))
        end = output
        let fail: (Error) -> Void = { output.finish(throwing: $0) }
        do {
            let descriptor = provider.descriptor
            guard provider.status.canStart, codec.isSupported(by: descriptor, live: live) else {
                throw FlowError("The selected camera or video mode is unavailable.")
            }
            let config = try descriptor.configuration(quality: quality, direct: codec == .passthrough)
            try await provider.requestAccess()
            guard !stopRequested, UIApplication.shared.applicationState != .background else {
                throw CancellationError()
            }
            guard provider.status.canStart else { throw FlowError("The camera is no longer available.") }
            phase = .connecting
            let (id, grant) = try await api.register(repository: repository,
                                                     device: descriptor.backendDeviceType, live: live)
            guard !stopRequested else { throw CancellationError() }
            if live {
                let publisher = LivePublisher(api: api, id: id, codec: codec)
                try await publisher.open(grant: grant, secure: secure, failure: fail)
                transport = publisher
            } else {
                try await api.begin(id, grant: grant)
                transport = HTTPRecorder(api: api, id: id, codec: codec, failure: fail)
            }
            guard !stopRequested, let transport else { throw CancellationError() }
            session = try provider.openSession(config: config, output: output) { [weak self] event in
                self?.receive(event, run: run)
            }
            UIApplication.shared.isIdleTimerDisabled = true
            watchdog = Task {
                try? await Task.sleep(for: .seconds(20))
                guard !Task.isCancelled else { return }
                output.finish(throwing: FlowError("No video after 20 seconds. Check the camera and try again."))
            }
            var count = 0
            var tick = Date()
            for try await sample in frames {
                try await transport.send(sample)
                if started == nil {
                    watchdog?.cancel()
                    started = Date()
                    tick = Date()
                }
                if !stopRequested && (phase == .paused || phase == .connecting) {
                    phase = live ? .live : .recording
                }
                let renderer = preview.sampleBufferRenderer
                if renderer.status == .failed { renderer.flush() }
                if renderer.isReadyForMoreMediaData { renderer.enqueue(sample) }
                count += 1
                let elapsed = Date().timeIntervalSince(tick)
                if elapsed >= 1, let size = sample.formatDescription?.dimensions {
                    stats = "\(size.width) × \(size.height)  ·  \(Int((Double(count) / elapsed).rounded())) fps"
                    count = 0
                    tick = Date()
                }
            }
        } catch is CancellationError {
            status = "Start cancelled."
        } catch { problem = error }

        phase = .finishing
        stopRequested = true
        watchdog?.cancel()
        output.finish()
        end = nil
        runID = nil
        await session?.stop()
        session = nil
        await preview.sampleBufferRenderer.flush(removingDisplayedImage: true)
        do { try await transport?.finish() }
        catch { problem = problem ?? error }
        if let problem {
            status = problem.localizedDescription
        } else if started != nil {
            status = "Session closed. Check processing and playback in the dashboard."
        }
        UIApplication.shared.isIdleTimerDisabled = false
        endBackground()
        phase = .idle
    }
}
