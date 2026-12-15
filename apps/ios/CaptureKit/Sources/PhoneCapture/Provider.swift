import AVFoundation
import CaptureCore
import UIKit

@MainActor
public final class Provider: CaptureProvider {
    public let descriptor = CaptureDescriptor(
        id: "phone", name: "iPhone", icon: "iphone", backendDeviceType: "iphone_camera_ios",
        order: 20, supportsPhoto: true
    )
    public let status = CaptureStatus()

    public init() {}

    public func requestAccess() async throws {
        guard await AVCaptureDevice.requestAccess(for: .video) else {
            throw CaptureError("Enable camera access for EgoFlow in Settings.")
        }
    }

    public func openSession(config: CaptureConfig, output: Frames.Continuation,
                            event: @escaping CaptureEventHandler) throws -> any CaptureSession {
        guard !config.direct else { throw CaptureError("Direct HEVC requires a compatible camera.") }
        let session = PhoneSession(event: event)
        session.camera.start(quality: config.quality, output: output)
        return session
    }
}

@MainActor
private final class PhoneSession: CaptureSession {
    let camera = PhoneCamera()
    private let event: CaptureEventHandler

    init(event: @escaping CaptureEventHandler) { self.event = event }
    func takePhoto() { camera.snapshot(event) }
    func stop() async { await camera.stop() }
}

// Session configuration and startRunning must stay off the UI thread.
// All mutable state and AVCaptureSession calls are confined to the delegate queue.
private final class PhoneCamera: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate, @unchecked Sendable {
    private let queue = DispatchQueue(label: "io.egoflow.phone")
    private let session = AVCaptureSession()
    private var output: Frames.Continuation?
    private var current: CVPixelBuffer?
    private var interruption: NSObjectProtocol?

    func start(quality: Quality, output: Frames.Continuation) {
        queue.async { [self] in
            do {
                self.output = output
                guard let device = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back)
                else { throw CaptureError("No iPhone camera available.") }
                let input = try AVCaptureDeviceInput(device: device)
                let video = AVCaptureVideoDataOutput()
                video.alwaysDiscardsLateVideoFrames = true
                video.setSampleBufferDelegate(self, queue: queue)
                guard session.canAddInput(input), session.canAddOutput(video) else {
                    throw CaptureError("Cannot configure the iPhone camera.")
                }
                let preset: AVCaptureSession.Preset
                switch quality {
                case .high: preset = .hd1280x720
                case .medium: preset = .iFrame960x540
                case .low: preset = .vga640x480
                }
                session.addInput(input)
                if session.canSetSessionPreset(preset) { session.sessionPreset = preset }
                session.addOutput(video)
                if let link = video.connection(with: .video), link.isVideoRotationAngleSupported(90) {
                    link.videoRotationAngle = 90
                }
                interruption = NotificationCenter.default.addObserver(forName: AVCaptureSession.wasInterruptedNotification,
                                                                       object: session, queue: nil) { _ in
                    output.finish(throwing: CaptureError("Camera interrupted."))
                }
                session.startRunning()
            } catch { output.finish(throwing: error) }
        }
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer,
                       from connection: AVCaptureConnection) {
        current = sampleBuffer.imageBuffer
        self.output?.yield(sampleBuffer)
    }

    func snapshot(_ event: @escaping CaptureEventHandler) {
        queue.async { [self] in
            guard let current else { return }
            let frame = CIImage(cvPixelBuffer: current)
            guard let cg = CIContext().createCGImage(frame, from: frame.extent) else {
                Task { @MainActor in event(.notice("Photo capture failed.")) }
                return
            }
            Task { @MainActor in event(.photo(UIImage(cgImage: cg))) }
        }
    }

    func stop() async {
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            queue.async { [self] in
                defer { continuation.resume() }
                guard let output = self.output else { return }
                if let interruption { NotificationCenter.default.removeObserver(interruption) }
                self.output = nil
                session.stopRunning()
                session.inputs.forEach { session.removeInput($0) }
                session.outputs.forEach { session.removeOutput($0) }
                current = nil
                output.finish()
            }
        }
    }
}
