/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the license found in the
 * LICENSE file in the root directory of this source tree.
 * Adapted for EgoFlow from Meta CameraAccess. See README.md.
 */

import AVFoundation
import MWDATCamera
import MWDATCore
import UIKit

enum Quality: String, CaseIterable {
    case low = "Low", medium = "Medium", high = "High"

    var resolution: StreamingResolution {
        switch self {
        case .low: return .low
        case .medium: return .medium
        case .high: return .high
        }
    }
}

typealias Frames = AsyncThrowingStream<CMSampleBuffer, Error>

@MainActor
final class Glasses: ObservableObject {
    @Published var registered = false
    @Published var available = false
    @Published var problem: String?
    private var selector: AutoDeviceSelector?
    private var session: DeviceSession?
    private var camera: MWDATCamera.Camera?
    private var monitoring = [Task<Void, Never>]()
    private var tokens = ListenerTokenBag()
    private var output: Frames.Continuation?
    private var configured = false
    var paused: (Bool) -> Void = { _ in }
    var photo: (UIImage) -> Void = { _ in }

    private static let setup = Result { try Wearables.configure() }

    init() {
        do {
            try Self.setup.get()
            configured = true
        } catch {
            problem = "Meta setup failed. Check the iOS integration and signing team."
            return
        }
        let sdk = Wearables.shared
        let selector = AutoDeviceSelector(wearables: sdk)
        self.selector = selector
        registered = sdk.registrationState == .registered
        monitoring.append(Task { [weak self] in
            for await state in sdk.registrationStateStream() {
                self?.registered = state == .registered
                if state != .registered {
                    self?.output?.finish(throwing: FlowError("Glasses registration ended."))
                }
            }
        })
        monitoring.append(Task { [weak self] in
            for await id in selector.activeDeviceStream() { self?.available = id != nil }
        })
    }

    deinit { monitoring.forEach { $0.cancel() } }

    func toggleRegistration() async {
        guard configured else { problem = "Meta SDK configuration unavailable."; return }
        do {
            if registered { try await Wearables.shared.startUnregistration() }
            else { try await Wearables.shared.startRegistration() }
        } catch { problem = error.localizedDescription }
    }

    func handle(_ url: URL) async {
        guard configured, url.scheme == "egoflow",
              URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?
                  .contains(where: { $0.name == "metaWearablesAction" }) == true else { return }
        do { _ = try await Wearables.shared.handleUrl(url) }
        catch { problem = error.localizedDescription }
    }

    func requestAccess() async throws {
        guard registered && available else { throw FlowError("Connect your glasses in Meta AI first.") }
        if try await Wearables.shared.checkPermissionStatus(.camera) != .granted {
            guard try await Wearables.shared.requestPermission(.camera) == .granted else {
                throw FlowError("Allow glasses camera access in Meta AI.")
            }
        }
    }

    func start(quality: Quality, direct: Bool, output: Frames.Continuation) throws {
        guard registered, let selector else { throw FlowError("Register with Meta AI first.") }
        let device = try Wearables.shared.createSession(deviceSelector: selector)
        self.session = device
        self.output = output
        device.statePublisher.listen { [weak self, weak device] state in
            Task { @MainActor in
                guard let self, let device, self.session === device else { return }
                switch state {
                case .started:
                    if self.camera == nil {
                        do { try self.attach(device, quality: quality, direct: direct, output: output) }
                        catch { output.finish(throwing: error) }
                    }
                    self.paused(false)
                case .paused: self.paused(true)
                case .stopped: output.finish(throwing: FlowError("The glasses ended the session."))
                default: break
                }
            }
        }.store(in: tokens)
        device.errorPublisher.listen { error in
            if error != .dwaOutOfStuRange { output.finish(throwing: error) }
        }.store(in: tokens)
        try device.start()
    }

    private func attach(_ device: DeviceSession, quality: Quality, direct: Bool,
                        output: Frames.Continuation) throws {
        let config = StreamConfiguration(videoCodec: direct ? .hvc1 : .raw,
                                         resolution: quality.resolution, frameRate: 30)
        guard let camera = try device.addCamera(config: config) else {
            throw FlowError("The glasses camera is unavailable.")
        }
        self.camera = camera
        let stream = camera.stream
        stream.videoFramePublisher.listen { frame in
            if case .dropped = output.yield(frame.sampleBuffer), direct {
                // A missing inter-frame would invalidate the rest of this HEVC GOP.
                output.finish(throwing: FlowError("HEVC queue full. Try a lower resolution."))
            }
        }.store(in: tokens)
        stream.statePublisher.listen { [weak self, weak camera] state in
            Task { @MainActor in
                guard let self, let camera, self.camera === camera else { return }
                switch state {
                case .paused: self.paused(true)
                case .streaming: self.paused(false)
                case .stopped where camera.stream.state == .stopped:
                    output.finish(throwing: FlowError("The glasses stopped sending video."))
                default: break
                }
            }
        }.store(in: tokens)
        stream.errorPublisher.listen { [weak self, weak camera] error in
            switch error {
            case .hingesClosed, .thermalHot, .batteryLow, .peakPowerLimit:
                Task { @MainActor in
                    guard let self, let camera, self.camera === camera else { return }
                    self.paused(true)
                }
            case .photoCaptureFailed:
                Task { @MainActor in self?.problem = "Photo capture failed." }
            default: output.finish(throwing: error)
            }
        }.store(in: tokens)
        stream.photoDataPublisher.listen { [weak self, weak camera] data in
            Task { @MainActor in
                guard let self, let camera, self.camera === camera, let image = UIImage(data: data.data) else { return }
                self.photo(image)
            }
        }.store(in: tokens)
        stream.start()
    }

    func takePhoto() {
        if camera?.stream.capturePhoto(format: .jpeg) != true { problem = "Camera is not ready." }
    }

    func stop() {
        output = nil
        tokens.clear()
        tokens = ListenerTokenBag()
        camera?.stop()
        camera = nil
        session?.stop()
        session = nil
    }
}

// Session configuration and startRunning must stay off the UI thread.
final class PhoneCapture: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate {
    private let queue = DispatchQueue(label: "io.egoflow.phone")
    private let session = AVCaptureSession()
    private var output: Frames.Continuation?
    private var interruption: NSObjectProtocol?

    func start(quality: Quality, output: Frames.Continuation) {
        queue.async { [self] in
            do {
                self.output = output
                guard let device = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back)
                else { throw FlowError("No iPhone camera available.") }
                let input = try AVCaptureDeviceInput(device: device)
                let video = AVCaptureVideoDataOutput()
                video.alwaysDiscardsLateVideoFrames = true
                video.setSampleBufferDelegate(self, queue: queue)
                guard session.canAddInput(input), session.canAddOutput(video) else {
                    throw FlowError("Cannot configure the iPhone camera.")
                }
                let preset: AVCaptureSession.Preset = quality == .high ? .hd1280x720 : (quality == .medium ? .iFrame960x540 : .vga640x480)
                session.addInput(input)
                if session.canSetSessionPreset(preset) { session.sessionPreset = preset }
                session.addOutput(video)
                if let link = video.connection(with: .video), link.isVideoRotationAngleSupported(90) {
                    link.videoRotationAngle = 90
                }
                interruption = NotificationCenter.default.addObserver(forName: AVCaptureSession.wasInterruptedNotification,
                                                                       object: session, queue: nil) { _ in
                    output.finish(throwing: FlowError("Camera interrupted."))
                }
                session.startRunning()
            } catch { output.finish(throwing: error) }
        }
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer,
                       from connection: AVCaptureConnection) {
        self.output?.yield(sampleBuffer)
    }

    func stop() {
        queue.async { [self] in
            if let interruption { NotificationCenter.default.removeObserver(interruption) }
            self.output = nil
            session.stopRunning()
            session.inputs.forEach { session.removeInput($0) }
            session.outputs.forEach { session.removeOutput($0) }
        }
    }
}
