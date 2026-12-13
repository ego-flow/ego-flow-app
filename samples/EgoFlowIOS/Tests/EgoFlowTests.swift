/*
 * Mock camera setup adapted from Meta CameraAccessTests.
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved. See LICENSE in the repository root.
 */

import XCTest
import MWDATMockDevice
import AVFoundation
@testable import EgoFlow

private let sessionID = "df41986c-b466-4ee8-ad87-cac2568b65a8"
private let path = "live/repo/\(sessionID)"

// The tests are serial. Only the injected ephemeral session uses this protocol.
private final class Stub: URLProtocol {
    static var reply: ((URLRequest, Data) throws -> (Int, [String: Any]))?
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        do {
            var body = request.httpBody ?? Data()
            if let stream = request.httpBodyStream {
                stream.open()
                defer { stream.close() }
                var buf = [UInt8](repeating: 0, count: 4096)
                while true {
                    let n = stream.read(&buf, maxLength: buf.count)
                    guard n > 0 else { break }
                    body.append(contentsOf: buf.prefix(n))
                }
            }
            let (code, json) = try XCTUnwrap(Self.reply)(request, body)
            let response = HTTPURLResponse(url: request.url!, statusCode: code, httpVersion: nil,
                                           headerFields: ["X-Refreshed-Token": "rotated"])!
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: try JSONSerialization.data(withJSONObject: json))
            client?.urlProtocolDidFinishLoading(self)
        } catch { client?.urlProtocol(self, didFailWithError: error) }
    }
}

final class EgoFlowTests: XCTestCase {
    private func client() throws -> API {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.protocolClasses = [Stub.self]
        return try API(address: "http://127.0.0.1:3000", user: " test ", password: "pw",
                       session: URLSession(configuration: cfg))
    }

    override func tearDown() {
        Stub.reply = nil
        super.tearDown()
    }

    func testLoginRefreshRegistrationAndClose() async throws {
        var calls = [String]()
        Stub.reply = { req, data in
            let route = req.url!.path
            calls.append(route)
            let json = data.isEmpty ? [:] : try JSONDecoder().decode([String: String].self, from: data)
            let auth = req.value(forHTTPHeaderField: "Authorization")
            switch route {
            case "/api/v1/auth/app/login":
                XCTAssertNil(auth)
                XCTAssertEqual(json, ["id": "test", "password": "pw"])
                return (200, ["token": "token\(calls.count)"])
            case "/api/v1/repositories/maintain":
                XCTAssertEqual(req.httpMethod, "GET")
                if calls.count == 2 {
                    XCTAssertEqual(auth, "Bearer token1")
                    return (401, [:])
                }
                XCTAssertEqual(auth, "Bearer token3")
                return (200, ["repositories": [["id": "r", "name": "repo"]]])
            case "/api/v1/streams/register":
                XCTAssertEqual(auth, "Bearer rotated")
                XCTAssertEqual(json, ["deviceType": "meta_glasses_ios", "repositoryId": "r", "ingestType": "MEDIAMTX"])
                return (200, ["recordingSessionId": sessionID])
            case "/api/v1/streams/\(sessionID)/publish-ticket":
                return (200, ["publish_ticket": "abc+/=", "stream_path": path])
            case "/api/v1/recordings/\(sessionID)/close-intent":
                XCTAssertEqual(json["reason"], "NORMAL_DISCONNECT")
                return (200, [:])
            default: throw FlowError("Unexpected route \(route)")
            }
        }
        let api = try client()
        try await api.login()
        let repos = try await api.repositories()
        let (id, grant) = try await api.register(repository: XCTUnwrap(repos.first?.id), device: "meta_glasses_ios", live: true)
        let endpoint = try grant.endpoint(server: await api.server, secure: true)
        XCTAssertEqual(endpoint.connection, "rtmps://127.0.0.1:1936/live")
        XCTAssertEqual(endpoint.key, "repo/\(id)?ticket=abc%2B%2F%3D")
        try await api.closeLive(id)
        XCTAssertEqual(calls.count, 7)
    }

    func testRejectIncorrectAcknowledgement() async throws {
        Stub.reply = { _, _ in (200, ["bytes_received": 5, "last_sequence": 0]) }
        let api = try client()
        do {
            try await api.upload(sessionID, data: Data([1]), sequence: 0, offset: 0)
            XCTFail("Mismatched byte count should fail")
        } catch let error as FlowError { XCTAssertTrue(error.message.contains("chunk")) }
    }

    private func frame(_ i: Int) throws -> CMSampleBuffer {
        var storage: CVPixelBuffer?
        let attributes = [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary
        CVPixelBufferCreate(nil, 320, 240, kCVPixelFormatType_32BGRA, attributes, &storage)
        let pixels = try XCTUnwrap(storage)
        CVPixelBufferLockBaseAddress(pixels, [])
        memset(CVPixelBufferGetBaseAddress(pixels), Int32(60 + i * 2), CVPixelBufferGetDataSize(pixels))
        CVPixelBufferUnlockBaseAddress(pixels, [])
        var description: CMVideoFormatDescription?
        CMVideoFormatDescriptionCreateForImageBuffer(allocator: nil, imageBuffer: pixels, formatDescriptionOut: &description)
        var timing = CMSampleTimingInfo(duration: CMTime(value: 1, timescale: 30),
                                        presentationTimeStamp: CMTime(value: Int64(300 + i), timescale: 30),
                                        decodeTimeStamp: .invalid)
        var sample: CMSampleBuffer?
        CMSampleBufferCreateReadyWithImageBuffer(allocator: nil, imageBuffer: pixels,
            formatDescription: try XCTUnwrap(description), sampleTiming: &timing, sampleBufferOut: &sample)
        return try XCTUnwrap(sample)
    }

    private func frames(to transport: Transport) async throws {
        for i in 0..<75 {
            try await transport.send(frame(i))
            try await Task.sleep(for: .milliseconds(34))
        }
        try await transport.finish()
    }

    func testPlayableHTTPRecording() async throws {
        try await checkRecording(.avc)
    }

    func testPlayableHEVCRecording() async throws {
        try await checkRecording(.hevc)
    }

    private func checkRecording(_ codec: Encoding) async throws {
        var file = Data()
        var count = 0
        var finished = false
        let prefix = "/api/v1/http-streams/\(sessionID)"
        Stub.reply = { req, data in
            XCTAssertEqual(req.httpMethod, "POST")
            switch req.url!.path {
            case "/api/v1/streams/register":
                let json = try JSONDecoder().decode([String: String].self, from: data)
                XCTAssertEqual(json["ingestType"], "HTTP")
                return (201, ["recordingSessionId": sessionID])
            case "/api/v1/streams/\(sessionID)/publish-ticket":
                return (200, ["publish_ticket": "test", "stream_path": path])
            case prefix + "/start":
                XCTAssertEqual(try JSONDecoder().decode([String: String].self, from: data)["publish_ticket"], "test")
                return (200, ["bytes_received": 0, "last_sequence": NSNull()])
            case prefix + "/chunks":
                XCTAssertEqual(req.value(forHTTPHeaderField: "X-Chunk-Sequence"), String(count))
                XCTAssertEqual(req.value(forHTTPHeaderField: "X-Chunk-Offset"), String(file.count))
                XCTAssertEqual(req.value(forHTTPHeaderField: "Content-Type"), "application/octet-stream")
                file.append(data)
                count += 1
                return (200, ["bytes_received": file.count, "last_sequence": count - 1])
            case prefix + "/finish":
                XCTAssertEqual(try JSONDecoder().decode([String: Int].self, from: data)["total_bytes"], file.count)
                finished = true
                return (200, ["bytes_received": file.count])
            default: throw FlowError("Unexpected HTTP request")
            }
        }
        let api = try client()
        let (id, grant) = try await api.register(repository: "r", device: "iphone_camera_ios", live: false)
        try await api.begin(id, grant: grant)
        let recorder = HTTPRecorder(api: api, id: id, codec: codec) { XCTFail($0.localizedDescription) }
        try await frames(to: recorder)
        XCTAssertTrue(finished)
        XCTAssertGreaterThanOrEqual(count, 3)
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID()).mp4")
        defer { try? FileManager.default.removeItem(at: url) }
        try file.write(to: url)
        let asset = AVURLAsset(url: url)
        let tracks = try await asset.loadTracks(withMediaType: .video)
        let formats = try await XCTUnwrap(tracks.first).load(.formatDescriptions)
        XCTAssertEqual(formats.first?.mediaSubType, codec == .avc ? .h264 : .hevc)
        let time = try await asset.load(.duration)
        XCTAssertEqual(time.seconds, 2.5, accuracy: 0.2)
        let (image, _) = try await AVAssetImageGenerator(asset: asset).image(at: CMTime(value: 1, timescale: 1))
        XCTAssertEqual(image.width, 320)
    }

    func testLocalRTMP() async throws {
        let mode = ProcessInfo.processInfo.environment["EGOFLOW_RTMP_TEST"] ?? ""
        try XCTSkipUnless(["1", "hevc", "direct"].contains(mode), "Requires loopback RTMP receiver")
        let codec: Encoding = mode == "direct" ? .passthrough : (mode == "hevc" ? .hevc : .avc)
        Stub.reply = { req, _ in
            XCTAssertEqual(req.url!.path, "/api/v1/recordings/\(sessionID)/close-intent")
            return (200, [:])
        }
        let publisher = LivePublisher(api: try client(), id: sessionID, codec: codec)
        try await publisher.open(grant: Grant(publish_ticket: "demo", stream_path: path), secure: false) {
            XCTFail($0.localizedDescription)
        }
        if codec == .passthrough {
            try await checkGlasses(direct: true, publisher: publisher)
            try await publisher.finish()
        } else {
            try await frames(to: publisher)
        }
    }
}

extension EgoFlowTests {
    private func makeFeed(_ url: URL) async throws {
        let writer = try AVAssetWriter(outputURL: url, fileType: .mp4)
        let video = AVAssetWriterInput(mediaType: .video, outputSettings: [
            AVVideoCodecKey: AVVideoCodecType.hevc, AVVideoWidthKey: 320, AVVideoHeightKey: 240,
            // The mock camera replaces timestamps in input order. Use low-latency HEVC without B-frames.
            AVVideoCompressionPropertiesKey: [AVVideoAllowFrameReorderingKey: false]
        ])
        writer.add(video)
        guard writer.startWriting() else { throw FlowError("Cannot make test video") }
        writer.startSession(atSourceTime: CMTime(value: 10, timescale: 1))
        for i in 0..<90 {
            while !video.isReadyForMoreMediaData && writer.status == .writing {
                try await Task.sleep(for: .milliseconds(5))
            }
            guard try video.append(frame(i)) else { throw FlowError("Failed to create mock frame") }
        }
        video.markAsFinished()
        await writer.finishWriting()
        if let error = writer.error { throw error }
    }

    @MainActor
    func testMockGlassesDirect() async throws { try await checkGlasses(direct: true) }

    @MainActor
    func testMockGlassesRaw() async throws { try await checkGlasses(direct: false) }

    @MainActor
    private func checkGlasses(direct: Bool, publisher: LivePublisher? = nil) async throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID()).mp4")
        defer { try? FileManager.default.removeItem(at: url) }
        try await makeFeed(url)
        MockDeviceKit.shared.enable()
        addTeardownBlock { await MockDeviceKit.shared.disable() }
        let device = try MockDeviceKit.shared.pairGlasses(model: .rayBanMeta)
        device.powerOn()
        device.don()
        device.services.camera.setCameraFeed(fileURL: url)
        try await Task.sleep(for: .seconds(1))
        let glasses = Glasses()
        for _ in 0..<50 where !glasses.available || !glasses.registered {
            try await Task.sleep(for: .milliseconds(100))
        }
        try await glasses.requestAccess()
        let (frames, output) = Frames.makeStream(bufferingPolicy: .bufferingNewest(6))
        let deadline = Task {
            try await Task.sleep(for: .seconds(10))
            output.finish(throwing: FlowError("Mock camera timed out"))
        }
        defer {
            deadline.cancel()
            glasses.stop()
        }
        try glasses.start(quality: .medium, direct: direct, output: output)
        var iterator = frames.makeAsyncIterator()
        let count = publisher == nil ? 1 : 45
        for _ in 0..<count {
            guard let sample = try await iterator.next() else { return XCTFail("Camera stopped early") }
            if direct { XCTAssertEqual(sample.formatDescription?.mediaSubType, .hevc) }
            else { XCTAssertNotNil(sample.imageBuffer) }
            try await publisher?.send(sample)
        }
    }
}
