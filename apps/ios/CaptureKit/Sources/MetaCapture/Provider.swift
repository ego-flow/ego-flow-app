/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the license found in the
 * LICENSE file in the root directory of this source tree.
 * Adapted for EgoFlow from Meta CameraAccess. See README.md.
 */

import CaptureCore
import MWDATCamera
import MWDATCore
import UIKit

private extension Quality {
    var resolution: StreamingResolution {
        switch self {
        case .low: return .low
        case .medium: return .medium
        case .high: return .high
        }
    }
}

@MainActor
public final class Provider: CaptureProvider {
    public let descriptor = CaptureDescriptor(
        id: "meta", name: "Glasses", icon: "eyeglasses", backendDeviceType: "meta_glasses_ios",
        order: 10, setupLabel: "Connect my glasses", supportsPhoto: true, directHEVC: true
    )
    public let status = CaptureStatus(setup: .unavailable, available: false)
    private var selector: AutoDeviceSelector?
    private weak var active: GlassesSession?
    private var monitoring = [Task<Void, Never>]()
    private static let setup = Result { try Wearables.configure() }

    public init() {
        do { try Self.setup.get() }
        catch {
            status.notice = "Meta setup failed. Check the iOS integration and signing team."
            return
        }
        let sdk = Wearables.shared
        let selector = AutoDeviceSelector(wearables: sdk)
        self.selector = selector
        update(sdk.registrationState)
        monitoring.append(Task { [weak self] in
            for await state in sdk.registrationStateStream() { self?.update(state) }
        })
        monitoring.append(Task { [weak self] in
            for await id in selector.activeDeviceStream() { self?.status.available = id != nil }
        })
    }

    deinit { monitoring.forEach { $0.cancel() } }

    private func update(_ state: RegistrationState) {
        switch state {
        case .registered:
            status.setup = .ready
            status.notice = nil
        case .registering: status.setup = .connecting
        case .available, .unavailable: status.setup = .needsSetup
        }
        if state != .registered { active?.registrationEnded() }
    }

    public func setConnected(_ connected: Bool) async {
        guard selector != nil else { return }
        status.notice = nil
        do {
            if connected { try await Wearables.shared.startRegistration() }
            else { try await Wearables.shared.startUnregistration() }
        } catch { status.notice = error.localizedDescription }
    }

    public func handle(_ url: URL) async -> Bool {
        guard selector != nil, url.scheme == "egoflow",
              URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?
                  .contains(where: { $0.name == "metaWearablesAction" }) == true else { return false }
        do { _ = try await Wearables.shared.handleUrl(url) }
        catch { status.notice = error.localizedDescription }
        return true
    }

    public func requestAccess() async throws {
        guard status.canStart else { throw CaptureError("Connect your glasses in Meta AI first.") }
        if try await Wearables.shared.checkPermissionStatus(.camera) != .granted {
            guard try await Wearables.shared.requestPermission(.camera) == .granted else {
                throw CaptureError("Allow glasses camera access in Meta AI.")
            }
        }
    }

    public func openSession(config: CaptureConfig, output: Frames.Continuation,
                            event: @escaping CaptureEventHandler) throws -> any CaptureSession {
        guard status.canStart, let selector else { throw CaptureError("Connect your glasses in Meta AI first.") }
        let device = try Wearables.shared.createSession(deviceSelector: selector)
        let capture = GlassesSession(output: output, event: event)
        try capture.start(device: device, quality: config.quality, direct: config.direct)
        active = capture
        return capture
    }
}

@MainActor
private final class GlassesSession: CaptureSession {
    private var session: DeviceSession?
    private var camera: MWDATCamera.Camera?
    private let tokens = ListenerTokenBag()
    private let output: Frames.Continuation
    private let event: CaptureEventHandler

    init(output: Frames.Continuation, event: @escaping CaptureEventHandler) {
        self.output = output
        self.event = event
    }

    func registrationEnded() {
        output.finish(throwing: CaptureError("Glasses registration ended."))
    }

    func start(device: DeviceSession, quality: Quality, direct: Bool) throws {
        let output = self.output
        self.session = device
        device.statePublisher.listen { [weak self, weak device] state in
            Task { @MainActor in
                guard let self, let device, self.session === device else { return }
                switch state {
                case .started:
                    if self.camera == nil {
                        do { try self.attach(device, quality: quality, direct: direct, output: output) }
                        catch { output.finish(throwing: error) }
                    }
                    self.event(.resumed)
                case .paused: self.event(.paused)
                case .stopped: output.finish(throwing: CaptureError("The glasses ended the session."))
                default: break
                }
            }
        }.store(in: tokens)
        device.errorPublisher.listen { error in
            if error != .dwaOutOfStuRange { output.finish(throwing: error) }
        }.store(in: tokens)
        do { try device.start() }
        catch {
            releaseDevice()
            throw error
        }
    }

    private func attach(_ device: DeviceSession, quality: Quality, direct: Bool,
                        output: Frames.Continuation) throws {
        let config = StreamConfiguration(videoCodec: direct ? .hvc1 : .raw,
                                         resolution: quality.resolution, frameRate: 30)
        guard let camera = try device.addCamera(config: config) else {
            throw CaptureError("The glasses camera is unavailable.")
        }
        self.camera = camera
        let stream = camera.stream
        stream.videoFramePublisher.listen { frame in
            if case .dropped = output.yield(frame.sampleBuffer), direct {
                // A missing inter-frame would invalidate the rest of this HEVC GOP.
                output.finish(throwing: CaptureError("HEVC queue full. Try a lower resolution."))
            }
        }.store(in: tokens)
        stream.statePublisher.listen { [weak self, weak camera] state in
            Task { @MainActor in
                guard let self, let camera, self.camera === camera else { return }
                switch state {
                case .paused: self.event(.paused)
                case .streaming: self.event(.resumed)
                case .stopped where camera.stream.state == .stopped:
                    output.finish(throwing: CaptureError("The glasses stopped sending video."))
                default: break
                }
            }
        }.store(in: tokens)
        stream.errorPublisher.listen { [weak self, weak camera] error in
            switch error {
            case .hingesClosed, .thermalHot, .batteryLow, .peakPowerLimit:
                Task { @MainActor in
                    guard let self, let camera, self.camera === camera else { return }
                    self.event(.paused)
                }
            case .photoCaptureFailed:
                Task { @MainActor in
                    guard let self, let camera, self.camera === camera else { return }
                    self.event(.notice("Photo capture failed."))
                }
            default: output.finish(throwing: error)
            }
        }.store(in: tokens)
        stream.photoDataPublisher.listen { [weak self, weak camera] data in
            Task { @MainActor in
                guard let self, let camera, self.camera === camera, let image = UIImage(data: data.data) else { return }
                self.event(.photo(image))
            }
        }.store(in: tokens)
        stream.start()
    }

    func takePhoto() {
        if camera?.stream.capturePhoto(format: .jpeg) != true { event(.notice("Camera is not ready.")) }
    }

    func stop() async {
        releaseDevice()
        output.finish()
    }

    private func releaseDevice() {
        guard session != nil else { return }
        tokens.clear()
        camera?.stop()
        camera = nil
        session?.stop()
        session = nil
    }
}
