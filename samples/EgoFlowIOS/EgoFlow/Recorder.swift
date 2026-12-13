import AVFoundation
import SwiftUI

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
    private let phone = PhoneCapture()
    private var current: CMSampleBuffer?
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
        // A permission prompt can temporarily send the user to Meta AI.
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

    func snapshot() {
        if let buffer = current?.imageBuffer {
            let frame = CIImage(cvPixelBuffer: buffer)
            if let cg = CIContext().createCGImage(frame, from: frame.extent) {
                image = UIImage(cgImage: cg)
            }
        }
    }

    func record(api: API, repository: String, glasses: Glasses?, live: Bool, secure: Bool,
                codec: Encoding, quality: Quality) async {
        guard phase == .idle else { return }
        stopRequested = false
        phase = .preparing
        status = ""
        stats = ""
        started = nil
        var transport: Transport?
        var problem: Error?
        let (frames, output) = Frames.makeStream(bufferingPolicy: .bufferingNewest(6))
        end = output
        let fail: (Error) -> Void = { output.finish(throwing: $0) }
        do {
            if let glasses {
                try await glasses.requestAccess()
            } else if !(await AVCaptureDevice.requestAccess(for: .video)) {
                throw FlowError("Enable camera access for EgoFlow in Settings.")
            }
            guard !stopRequested, UIApplication.shared.applicationState != .background else {
                throw CancellationError()
            }
            phase = .connecting
            let device = glasses == nil ? "iphone_camera_ios" : "meta_glasses_ios"
            let (id, grant) = try await api.register(repository: repository, device: device, live: live)
            if live {
                let publisher = LivePublisher(api: api, id: id, codec: codec)
                try await publisher.open(grant: grant, secure: secure, failure: fail)
                transport = publisher
            } else {
                try await api.begin(id, grant: grant)
                transport = HTTPRecorder(api: api, id: id, codec: codec, failure: fail)
            }
            guard !stopRequested, let transport else { throw CancellationError() }
            if let glasses {
                glasses.photo = { [weak self] in self?.image = $0 }
                glasses.paused = { [weak self] paused in
                    guard let self, !self.stopRequested else { return }
                    if paused { self.phase = .paused }
                }
                try glasses.start(quality: quality, direct: codec == .passthrough, output: output)
            } else {
                phone.start(quality: quality, output: output)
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
                current = sample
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
        glasses?.stop()
        phone.stop()
        current = nil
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
