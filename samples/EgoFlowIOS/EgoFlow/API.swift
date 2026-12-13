import Foundation

struct FlowError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

struct Repository: Decodable, Identifiable, Hashable {
    let id: String
    let name: String
    let visibility: String?
}

struct Grant: Decodable {
    let publish_ticket: String
    let stream_path: String

    func endpoint(server: URL, secure: Bool) throws -> (connection: String, key: String) {
        let parts = stream_path.split(separator: "/")
        var url = URLComponents()
        url.scheme = secure ? "rtmps" : "rtmp"
        url.host = server.host
        url.port = secure ? 1936 : 1935
        url.path = "/live"
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "-._~"))
        guard parts.count >= 3, parts.first == "live", !stream_path.contains("?"),
              let connection = url.string, !publish_ticket.isEmpty,
              let ticket = publish_ticket.addingPercentEncoding(withAllowedCharacters: allowed)
        else { throw FlowError("Invalid publish grant.") }
        return (connection, parts.dropFirst().joined(separator: "/") + "?ticket=" + ticket)
    }
}

// Do not forward a login or a publish ticket to a redirected host.
private final class NoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

actor API {
    let server: URL
    private let session: URLSession
    private let loginData: Data
    private var token = ""
    private let redirects = NoRedirect()

    init(address: String, user: String, password: String, session: URLSession = URLSession(configuration: .ephemeral)) throws {
        guard let url = URL(string: address.trimmingCharacters(in: .whitespacesAndNewlines)),
              ["http", "https"].contains(url.scheme?.lowercased()), url.host?.isEmpty == false,
              url.user == nil, url.password == nil, url.query == nil, url.fragment == nil
        else { throw FlowError("Enter the server URL including http:// or https://.") }
        server = url
        self.session = session
        loginData = try JSONEncoder().encode(["id": user.trimmingCharacters(in: .whitespaces), "password": password])
    }

    private func request(_ path: String, body: Data? = nil, headers: [String: String] = [:],
                         retry: Bool = true) async throws -> Data {
        var req = URLRequest(url: server.appendingPathComponent("api/v1/" + path), timeoutInterval: 20)
        req.httpMethod = body == nil ? "GET" : "POST"
        req.httpBody = body
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        let authenticated = path != "auth/app/login"
        if authenticated {
            req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
        for (key, value) in headers { req.setValue(value, forHTTPHeaderField: key) }
        let (data, response) = try await session.data(for: req, delegate: redirects)
        guard let http = response as? HTTPURLResponse else { throw FlowError("No server response.") }
        if authenticated && retry && http.statusCode == 401 {
            try await login()
            return try await request(path, body: body, headers: headers, retry: false)
        }
        guard (200...299).contains(http.statusCode) else {
            struct Failure: Decodable {
                struct Detail: Decodable { let message: String }
                let error: Detail
            }
            let detail = try? JSONDecoder().decode(Failure.self, from: data)
            throw FlowError(detail?.error.message ?? "Server returned HTTP \(http.statusCode).")
        }
        if let refresh = http.value(forHTTPHeaderField: "X-Refreshed-Token"), !refresh.isEmpty {
            token = refresh
        }
        return data
    }

    func login() async throws {
        struct Login: Decodable { let token: String }
        let data = try await request("auth/app/login", body: loginData)
        token = try JSONDecoder().decode(Login.self, from: data).token
        guard !token.isEmpty else { throw FlowError("Missing login token.") }
    }

    func repositories() async throws -> [Repository] {
        struct ListResponse: Decodable { let repositories: [Repository] }
        let data = try await request("repositories/maintain")
        return try JSONDecoder().decode(ListResponse.self, from: data).repositories
    }

    func register(repository: String, device: String, live: Bool) async throws -> (String, Grant) {
        struct Registration: Decodable { let recordingSessionId: String }
        let body = try JSONEncoder().encode(["repositoryId": repository, "deviceType": device,
                                             "ingestType": live ? "MEDIAMTX" : "HTTP"])
        let data = try await request("streams/register", body: body)
        let id = try JSONDecoder().decode(Registration.self, from: data).recordingSessionId
        guard UUID(uuidString: id) != nil else { throw FlowError("Invalid recording session.") }
        let grant = try await request("streams/\(id)/publish-ticket", body: Data("{}".utf8))
        return (id, try JSONDecoder().decode(Grant.self, from: grant))
    }

    func closeLive(_ id: String) async throws {
        _ = try await request("recordings/\(id)/close-intent",
                              body: JSONEncoder().encode(["reason": "NORMAL_DISCONNECT"]))
    }

    struct Progress: Decodable {
        let bytes_received: Int
        let last_sequence: Int?
    }

    func begin(_ id: String, grant: Grant) async throws {
        let body = try JSONEncoder().encode(["publish_ticket": grant.publish_ticket])
        let data = try await request("http-streams/\(id)/start", body: body)
        let state = try JSONDecoder().decode(Progress.self, from: data)
        guard state.bytes_received == 0, state.last_sequence == nil else {
            throw FlowError("This session already contains data.")
        }
    }

    func upload(_ id: String, data: Data, sequence: Int, offset: Int) async throws {
        let result = try await request("http-streams/\(id)/chunks", body: data, headers: [
            "Content-Type": "application/octet-stream", "X-Chunk-Sequence": String(sequence),
            "X-Chunk-Offset": String(offset)
        ])
        let state = try JSONDecoder().decode(Progress.self, from: result)
        guard state.bytes_received == offset + data.count, state.last_sequence == sequence else {
            throw FlowError("Server acknowledged a different chunk. Recording stopped.")
        }
    }

    func finish(_ id: String, bytes: Int) async throws {
        let body = try JSONEncoder().encode(["total_bytes": bytes])
        let result = try await request("http-streams/\(id)/finish", body: body)
        guard try JSONDecoder().decode(Progress.self, from: result).bytes_received == bytes else {
            throw FlowError("Final recording length did not match.")
        }
    }
}
