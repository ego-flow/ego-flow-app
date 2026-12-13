import AVFoundation
import HaishinKit
import RTMPHaishinKit
import VideoToolbox

enum Encoding: String, CaseIterable {
    case avc = "H.264", hevc = "H.265", passthrough = "Direct HEVC"
}

protocol Transport: AnyObject {
    func send(_ sample: CMSampleBuffer) async throws
    func finish() async throws
}

actor LivePublisher: Transport {
    private let connection = RTMPConnection()
    private let stream: RTMPStream
    private let api: API
    private let id: String
    private let codec: Encoding
    private var configured = false
    private var timeOffset = CMTime.zero
    private var monitors = [Task<Void, Never>]()

    init(api: API, id: String, codec: Encoding) {
        self.api = api
        self.id = id
        self.codec = codec
        stream = RTMPStream(connection: connection)
    }

    func open(grant: Grant, secure: Bool, failure: @escaping (Error) -> Void) async throws {
        let endpoint = try grant.endpoint(server: api.server, secure: secure)
        do {
            _ = try await connection.connect(endpoint.connection)
            _ = try await stream.publish(endpoint.key)
            for events in [await connection.status, await stream.status] {
                monitors.append(Task {
                    for await status in events {
                        guard !Task.isCancelled else { return }
                        if status.level == "error" || status.code.hasSuffix(".Connect.Closed") {
                            failure(FlowError("The live connection ended. Check your network."))
                            return
                        }
                    }
                })
            }
        } catch {
            try? await connection.close()
            throw FlowError("Could not publish. Check the media port and the server’s RTMP settings.")
        }
    }

    func send(_ sample: CMSampleBuffer) async throws {
        guard await connection.connected else { throw FlowError("Live server disconnected.") }
        let dts = sample.decodeTimeStamp.isNumeric ? sample.decodeTimeStamp : sample.presentationTimeStamp
        guard dts.isNumeric, let size = sample.formatDescription?.dimensions else {
            throw FlowError("Camera supplied a frame without timing or dimensions.")
        }
        if !configured {
            // Direct streams can join mid-GOP. Start at the first independently decodable frame.
            if codec == .passthrough && sample.sampleAttachments.first?[.notSync] != nil { return }
            // HaishinKit 2.2.5 drops a zero/negative first timestamp, which loses the initial keyframe.
            if dts <= .zero { timeOffset = CMTime(value: 1, timescale: 1) - dts }
            let profile = codec == .avc ? kVTProfileLevel_H264_Main_AutoLevel : kVTProfileLevel_HEVC_Main_AutoLevel
            let settings = VideoCodecSettings(videoSize: CGSize(width: Int(size.width), height: Int(size.height)),
                                              bitRate: 3_000_000, profileLevel: profile as String,
                                              allowFrameReordering: false, expectedFrameRate: 30)
            try await stream.setVideoSettings(settings)
            configured = true
        }
        if timeOffset == .zero {
            await stream.append(sample)
        } else {
            let timing = CMSampleTimingInfo(duration: sample.duration,
                                            presentationTimeStamp: sample.presentationTimeStamp + timeOffset,
                                            decodeTimeStamp: sample.decodeTimeStamp.isNumeric ? dts + timeOffset : .invalid)
            let shifted = try CMSampleBuffer(copying: sample, withNewTiming: [timing])
            await stream.append(shifted)
        }
    }

    func finish() async throws {
        monitors.forEach { $0.cancel() }
        // MediaMTX must still see the publisher when the server records close intent.
        let result: Result<Void, Error>
        do {
            try await api.closeLive(id)
            result = .success(())
        } catch { result = .failure(error) }
        _ = try? await stream.close()
        try? await connection.close()
        try result.get()
    }
}

// AVAssetWriter emits one initialization box followed by independently delivered moof/mdat pairs.
// Keep callbacks short and preserve ordering with a single bounded consumer.
final class Segments: NSObject, AVAssetWriterDelegate {
    private let output: AsyncThrowingStream<Data, Error>.Continuation
    private let upload: Task<Void, Error>

    init(api: API, id: String, failure: @escaping (Error) -> Void) {
        let (stream, continuation) = AsyncThrowingStream<Data, Error>.makeStream(bufferingPolicy: .bufferingOldest(8))
        output = continuation
        upload = Task {
            do {
                var sequence = 0
                var offset = 0
                for try await chunk in stream {
                    try await api.upload(id, data: chunk, sequence: sequence, offset: offset)
                    offset += chunk.count
                    sequence += 1
                }
                guard sequence > 1 else { throw FlowError("No video segment was produced.") }
                try await api.finish(id, bytes: offset)
            } catch {
                failure(error)
                throw error
            }
        }
    }

    func assetWriter(_ writer: AVAssetWriter, didOutputSegmentData data: Data,
                     segmentType: AVAssetSegmentType) {
        if case .dropped = output.yield(data) {
            output.finish(throwing: FlowError("Upload could not keep up with the recording."))
        }
    }

    func complete(error: Error?) async throws {
        output.finish(throwing: error)
        try await upload.value
    }
}

actor HTTPRecorder: Transport {
    private let writer: AVAssetWriter
    private let segments: Segments
    private let codec: Encoding
    private var input: AVAssetWriterInput?
    private var lastPTS = CMTime.invalid

    init(api: API, id: String, codec: Encoding, failure: @escaping (Error) -> Void) {
        self.codec = codec
        segments = Segments(api: api, id: id, failure: failure)
        writer = AVAssetWriter(contentType: .mpeg4Movie)
        writer.outputFileTypeProfile = .mpeg4AppleHLS
        writer.preferredOutputSegmentInterval = CMTime(seconds: 1, preferredTimescale: 600)
        writer.delegate = segments
    }

    func send(_ sample: CMSampleBuffer) async throws {
        let pts = sample.presentationTimeStamp
        guard pts.isNumeric, !lastPTS.isValid || pts > lastPTS else { return }
        if input == nil {
            guard let size = sample.formatDescription?.dimensions, sample.imageBuffer != nil else {
                throw FlowError("HTTP recording requires uncompressed video.")
            }
            let settings: [String: Any] = [
                AVVideoCodecKey: codec == .avc ? AVVideoCodecType.h264 : AVVideoCodecType.hevc,
                AVVideoWidthKey: Int(size.width), AVVideoHeightKey: Int(size.height),
                AVVideoScalingModeKey: AVVideoScalingModeResizeAspect,
                AVVideoCompressionPropertiesKey: [
                    AVVideoAverageBitRateKey: 3_000_000,
                    AVVideoMaxKeyFrameIntervalDurationKey: 1,
                    AVVideoAllowFrameReorderingKey: false
                ]
            ]
            let track = AVAssetWriterInput(mediaType: .video, outputSettings: settings)
            track.expectsMediaDataInRealTime = true
            guard writer.canAdd(track) else { throw FlowError("Video encoder unavailable.") }
            writer.add(track)
            writer.initialSegmentStartTime = pts
            guard writer.startWriting() else { throw writer.error ?? FlowError("Cannot start video encoder.") }
            writer.startSession(atSourceTime: pts)
            input = track
        }
        guard writer.status == .writing, let input else { throw writer.error ?? FlowError("Encoder stopped.") }
        guard input.isReadyForMoreMediaData else { return }
        guard input.append(sample) else { throw writer.error ?? FlowError("Encoder rejected video.") }
        lastPTS = pts
    }

    func finish() async throws {
        if writer.status == .writing {
            input?.markAsFinished()
            await writer.finishWriting()
        }
        let error = writer.status == .completed ? nil : writer.error ?? FlowError("No video was recorded.")
        try await segments.complete(error: error)
    }
}
