import CoreMedia
import Observation
import UIKit

public enum Quality: String, CaseIterable {
    case low = "Low", medium = "Medium", high = "High"
}

public struct CaptureError: LocalizedError {
    private let message: String
    public init(_ message: String) { self.message = message }
    public var errorDescription: String? { message }
}

public struct CaptureDescriptor {
    public let id: String
    public let name: String
    public let icon: String
    public let backendDeviceType: String
    public let order: Int
    public let setupLabel: String?
    public let supportsPhoto: Bool
    public let directHEVC: Bool
    public let qualities: [Quality]

    public init(id: String, name: String, icon: String, backendDeviceType: String, order: Int,
                setupLabel: String? = nil, supportsPhoto: Bool = false,
                directHEVC: Bool = false, qualities: [Quality] = Quality.allCases) {
        self.id = id
        self.name = name
        self.icon = icon
        self.backendDeviceType = backendDeviceType
        self.order = order
        self.setupLabel = setupLabel
        self.supportsPhoto = supportsPhoto
        self.directHEVC = directHEVC
        self.qualities = qualities
    }

    public func configuration(quality: Quality, direct: Bool) throws -> CaptureConfig {
        guard qualities.contains(quality), !direct || directHEVC else {
            throw CaptureError("The selected camera does not support this video configuration.")
        }
        return CaptureConfig(quality: quality, direct: direct)
    }
}

@MainActor @Observable
public final class CaptureStatus {
    public enum Setup { case unavailable, needsSetup, connecting, ready }
    public var setup: Setup
    public var available: Bool
    public var notice: String?
    public var canStart: Bool { setup == .ready && available }

    public init(setup: Setup = .ready, available: Bool = true) {
        self.setup = setup
        self.available = available
    }
}

/// One provider per linked device module. Registration outlives individual recordings.
@MainActor
public protocol CaptureProvider: AnyObject {
    var descriptor: CaptureDescriptor { get }
    var status: CaptureStatus { get }
    func setConnected(_ connected: Bool) async
    func handle(_ url: URL) async -> Bool
    func requestAccess() async throws
    func openSession(config: CaptureConfig, output: Frames.Continuation,
                     event: @escaping CaptureEventHandler) throws -> any CaptureSession
}

public extension CaptureProvider {
    func setConnected(_ connected: Bool) async {}
    func handle(_ url: URL) async -> Bool { false }
}

public struct CaptureConfig {
    public let quality: Quality
    public let direct: Bool
}

public typealias Frames = AsyncThrowingStream<CMSampleBuffer, Error>
public typealias CaptureEventHandler = @MainActor (CaptureEvent) -> Void

public enum CaptureEvent {
    case paused, resumed
    case photo(UIImage)
    case notice(String)
}

/// A single recording. Terminal failures finish the frame stream with an error.
/// stop() releases resources even after a failure and is safe to repeat.
@MainActor
public protocol CaptureSession: AnyObject {
    func takePhoto()
    func stop() async
}

@MainActor
public final class CaptureRegistry {
    public let providers: [any CaptureProvider]
    public let primary: any CaptureProvider

    public init(_ sources: [any CaptureProvider]) throws {
        let sorted = sources.sorted {
            ($0.descriptor.order, $0.descriptor.id) < ($1.descriptor.order, $1.descriptor.id)
        }
        guard let first = sorted.first else { throw CaptureError("No camera modules installed.") }
        var ids = Set<String>()
        for source in sorted {
            let info = source.descriptor
            guard !info.id.isEmpty, ids.insert(info.id).inserted else {
                throw CaptureError("Missing or duplicate camera ID: \(info.id)")
            }
            guard !info.qualities.isEmpty, Set(info.qualities).count == info.qualities.count,
                  !info.backendDeviceType.isEmpty else {
                throw CaptureError("Invalid camera configuration: \(info.id)")
            }
        }
        providers = sorted
        primary = first
    }

    public subscript(id: String) -> (any CaptureProvider)? {
        providers.first { $0.descriptor.id == id }
    }

    public func handle(_ url: URL) async {
        for provider in providers {
            if await provider.handle(url) { return }
        }
    }
}
