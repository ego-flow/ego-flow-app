/*
 * Mock camera setup adapted from Meta CameraAccessTests.
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved. See LICENSE in the repository root.
 */

import XCTest
import CaptureCore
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

    @MainActor
    private func checkRecording(_ codec: Encoding, device: String = "iphone_camera_ios",
                                run: ((API) async throws -> Void)? = nil) async throws {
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
                XCTAssertEqual(json["deviceType"], device)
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
        if let run {
            try await run(api)
        } else {
            let (id, grant) = try await api.register(repository: "r", device: device, live: false)
            try await api.begin(id, grant: grant)
            let recorder = HTTPRecorder(api: api, id: id, codec: codec) { XCTFail($0.localizedDescription) }
            try await frames(to: recorder)
        }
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
        let registry = try CaptureRegistry(linkedProviders())
        let glasses = try XCTUnwrap(registry["meta"])
        for _ in 0..<50 where !glasses.status.canStart {
            try await Task.sleep(for: .milliseconds(100))
        }
        try await glasses.requestAccess()
        let (frames, output) = Frames.makeStream(bufferingPolicy: .bufferingNewest(6))
        let deadline = Task {
            try await Task.sleep(for: .seconds(10))
            output.finish(throwing: FlowError("Mock camera timed out"))
        }
        defer { deadline.cancel() }
        let config = try glasses.descriptor.configuration(quality: .medium, direct: direct)
        let session = try glasses.openSession(config: config, output: output) { _ in }
        addTeardownBlock { await session.stop() }
        var iterator = frames.makeAsyncIterator()
        let count = publisher == nil ? 1 : 45
        for _ in 0..<count {
            guard let sample = try await iterator.next() else { return XCTFail("Camera stopped early") }
            if direct { XCTAssertEqual(sample.formatDescription?.mediaSubType, .hevc) }
            else { XCTAssertNotNil(sample.imageBuffer) }
            try await publisher?.send(sample)
        }
        await session.stop()
    }
}

// A third source exercises the same app-facing contract without the camera SDK or hardware.
@MainActor
private final class TestProvider: CaptureProvider {
    let descriptor = CaptureDescriptor(id: "fixture", name: "Test camera", icon: "camera",
                                       backendDeviceType: "test_camera", order: 15, supportsPhoto: true,
                                       qualities: [.low])
    let status = CaptureStatus()
    var denied = false
    var requests = 0
    var session: TestSession?
    var callbacks = 0

    func handle(_ url: URL) async -> Bool {
        guard url.host == "test" else { return false }
        callbacks += 1
        return true
    }

    func requestAccess() async throws {
        requests += 1
        if denied { throw CaptureError("Permission denied") }
    }

    func openSession(config: CaptureConfig, output: Frames.Continuation,
                     event: @escaping CaptureEventHandler) throws -> any CaptureSession {
        XCTAssertEqual(config.quality, .low)
        XCTAssertFalse(config.direct)
        let session = TestSession(output: output, event: event)
        self.session = session
        return session
    }
}

@MainActor
private final class TestSession: CaptureSession {
    let output: Frames.Continuation
    let event: CaptureEventHandler
    var stops = 0

    init(output: Frames.Continuation, event: @escaping CaptureEventHandler) {
        self.output = output
        self.event = event
    }

    func takePhoto() { event(.photo(UIImage())) }
    func stop() async {
        stops += 1
        output.finish()
    }
}

extension EgoFlowTests {
    @MainActor
    func testLinkedProvidersAndRegistry() async throws {
        let extra = TestProvider()
        let registry = try CaptureRegistry([extra] + linkedProviders().reversed())
        let ids = registry.providers.map { $0.descriptor.id }
        XCTAssertEqual(ids.filter { ["meta", "phone", "fixture"].contains($0) }, ["meta", "fixture", "phone"])
        XCTAssertThrowsError(try CaptureRegistry([extra, TestProvider()]))
        XCTAssertThrowsError(try CaptureRegistry([]))
        let meta = try XCTUnwrap(registry["meta"]).descriptor
        let phone = try XCTUnwrap(registry["phone"]).descriptor
        XCTAssertEqual(meta.backendDeviceType, "meta_glasses_ios")
        XCTAssertEqual(phone.backendDeviceType, "iphone_camera_ios")
        XCTAssertNotNil(meta.setupLabel)
        XCTAssertNil(phone.setupLabel)
        XCTAssertTrue(Encoding.passthrough.isSupported(by: meta, live: true))
        XCTAssertFalse(Encoding.passthrough.isSupported(by: meta, live: false))
        XCTAssertFalse(Encoding.passthrough.isSupported(by: phone, live: true))
        XCTAssertThrowsError(try phone.configuration(quality: .medium, direct: true))
        XCTAssertThrowsError(try extra.descriptor.configuration(quality: .high, direct: false))
        await registry.handle(try XCTUnwrap(URL(string: "egoflow://test")))
        XCTAssertEqual(extra.callbacks, 1)
    }

    @MainActor
    func testBlockedSourcesNeverRegisterStreams() async throws {
        let camera = TestProvider()
        let recorder = Recorder()
        let api = try client()
        Stub.reply = { _, _ in
            XCTFail("The app contacted the backend before validating the camera")
            return (400, [:])
        }
        camera.status.available = false
        await recorder.record(api: api, repository: "r", provider: camera, live: false, secure: false,
                              codec: .avc, quality: .low)
        camera.status.available = true
        await recorder.record(api: api, repository: "r", provider: camera, live: true, secure: false,
                              codec: .passthrough, quality: .low)
        XCTAssertEqual(camera.requests, 0)
        camera.denied = true
        await recorder.record(api: api, repository: "r", provider: camera, live: false, secure: false,
                              codec: .avc, quality: .low)
        XCTAssertEqual(camera.requests, 1)
        XCTAssertEqual(recorder.status, "Permission denied")
        XCTAssertEqual(recorder.phase, .idle)
        XCTAssertNil(camera.session)
    }

    @MainActor
    func testThirdProviderThroughRecorder() async throws {
        let camera = TestProvider()
        let recorder = Recorder()
        try await checkRecording(.avc, device: "test_camera") { api in
            let task = Task {
                await recorder.record(api: api, repository: "r", provider: camera, live: false, secure: false,
                                      codec: .avc, quality: .low)
            }
            defer { recorder.stop() }
            for _ in 0..<100 where camera.session == nil {
                try await Task.sleep(for: .milliseconds(20))
            }
            let session = try XCTUnwrap(camera.session, recorder.status)
            for i in 0..<75 {
                if i == 30 {
                    XCTAssertEqual(recorder.phase, .recording)
                    session.event(.paused)
                    XCTAssertEqual(recorder.phase, .paused)
                    session.event(.resumed)
                }
                session.output.yield(try self.frame(i))
                try await Task.sleep(for: .milliseconds(34))
            }
            XCTAssertEqual(recorder.phase, .recording)
            recorder.takePhoto()
            XCTAssertNotNil(recorder.image)
            recorder.stop()
            await task.value
            XCTAssertEqual(camera.requests, 1)
            XCTAssertEqual(session.stops, 1)
            XCTAssertEqual(recorder.phase, .idle)
            session.event(.notice("late callback"))
            XCTAssertNil(recorder.notice)
        }
    }
}
