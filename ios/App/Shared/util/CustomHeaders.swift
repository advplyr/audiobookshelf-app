//
//  CustomHeaders.swift
//  App
//

import Foundation
import RealmSwift

/// Custom headers of the saved servers. They are only sent to the server they belong to.
enum CustomHeaders {
    // Same as RESERVED_HEADER_NAMES in utils/customHeaders.js, in lower case
    private static let reservedNames: Set<String> = [
        "authorization", "host", "content-length", "content-type", "range", "connection",
        "transfer-encoding", "x-refresh-token", "user-agent", "accept-encoding",
    ]

    private static let tokenSymbols: Set<Character> = ["!", "#", "$", "%", "&", "'", "*", "+", "-", ".", "^", "_", "`", "|", "~"]

    /// Drops reserved and invalid headers
    static func sanitize(_ headers: [String: String]) -> [String: String] {
        var result: [String: String] = [:]
        for (name, value) in headers {
            guard isTokenName(name), !reservedNames.contains(name.lowercased()), isValidValue(value) else { continue }
            result[name] = value
        }
        return result
    }

    static func encode(_ headers: [String: String]) -> String {
        guard !headers.isEmpty, let data = try? JSONEncoder().encode(headers) else { return "" }
        return String(data: data, encoding: .utf8) ?? ""
    }

    static func decode(_ json: String) -> [String: String] {
        guard !json.isEmpty, let data = json.data(using: .utf8),
              let headers = try? JSONDecoder().decode([String: String].self, from: data) else { return [:] }
        return headers
    }

    /// Same scheme, host and port, and a path under the server's base path
    static func isUrl(_ url: URL, onServer address: String) -> Bool {
        guard isHttp(url), let server = URL(string: address), isHttp(server) else { return false }
        guard !url.path.split(separator: "/").contains("..") else { return false }
        guard url.scheme?.lowercased() == server.scheme?.lowercased() else { return false }
        guard let urlHost = url.host?.lowercased(), urlHost == server.host?.lowercased() else { return false }
        guard port(of: url) == port(of: server) else { return false }

        var base = server.path
        while base.hasSuffix("/") { base.removeLast() }
        if base.isEmpty { return true }
        return url.path == base || url.path.hasPrefix(base + "/")
    }

    /// Headers of the server the URL belongs to, checking the active server first
    static func forUrl(_ url: URL) -> [String: String] {
        return owningServer(for: url)?.headers ?? [:]
    }

    /// A header already set on the request wins
    static func apply(to request: inout URLRequest) {
        guard let url = request.url else { return }
        for (name, value) in forUrl(url) where request.value(forHTTPHeaderField: name) == nil {
            request.setValue(value, forHTTPHeaderField: name)
            // Keep the cookie store from replacing a custom Cookie header
            if name.lowercased() == "cookie" {
                request.httpShouldHandleCookies = false
            }
        }
    }

    /// Removes custom headers, and credentials when the redirect leaves the server
    static func redirected(_ request: URLRequest, from original: URLRequest?) -> URLRequest {
        var result = request
        guard let originalUrl = original?.url, let server = owningServer(for: originalUrl) else {
            apply(to: &result)
            return result
        }

        for (name, value) in server.headers where result.value(forHTTPHeaderField: name) == value {
            result.setValue(nil, forHTTPHeaderField: name)
        }

        let staysOnServer = request.url.map { isUrl($0, onServer: server.address) } ?? false
        if !staysOnServer {
            result.setValue(nil, forHTTPHeaderField: "Authorization")
            result.setValue(nil, forHTTPHeaderField: "x-refresh-token")
        }

        apply(to: &result)
        return result
    }

    // MARK: - Private

    // Returns plain values so no Realm object leaves the autoreleasepool
    private static func owningServer(for url: URL) -> (address: String, headers: [String: String])? {
        guard isHttp(url) else { return nil }

        return autoreleasepool { () -> (address: String, headers: [String: String])? in
            guard let realm = try? Realm() else { return nil }
            let activeIndex = realm.objects(ServerConnectionConfigActiveIndex.self).first?.index
            let configs = realm.objects(ServerConnectionConfig.self).sorted(by: { $0.index < $1.index })

            let active = configs.filter { $0.index == activeIndex }
            let others = configs.filter { $0.index != activeIndex }

            for config in active + others where isUrl(url, onServer: config.address) {
                return (address: config.address, headers: sanitize(decode(config.customHeadersJson)))
            }
            return nil
        }
    }

    private static func isTokenName(_ name: String) -> Bool {
        return !name.isEmpty && name.allSatisfy { char in
            char.isASCII && (char.isLetter || char.isNumber || tokenSymbols.contains(char))
        }
    }

    private static func isValidValue(_ value: String) -> Bool {
        return !value.isEmpty && value.unicodeScalars.allSatisfy { scalar in
            (scalar.value >= 0x20 && scalar.value <= 0x7E) || scalar.value == 0x09
        }
    }

    private static func isHttp(_ url: URL) -> Bool {
        let scheme = url.scheme?.lowercased()
        return scheme == "http" || scheme == "https"
    }

    private static func port(of url: URL) -> Int {
        if let port = url.port { return port }
        return url.scheme?.lowercased() == "https" ? 443 : 80
    }
}

// Follows redirects only while they stay on the server
final class RedirectProbeDelegate: NSObject, URLSessionDataDelegate {
    private let serverAddress: String?
    private let lock = NSLock()
    private var callbacks: [Int: (Bool) -> Void] = [:]

    init(serverAddress: String?) {
        self.serverAddress = serverAddress
    }

    func register(_ task: URLSessionDataTask, callback: @escaping (Bool) -> Void) {
        lock.lock()
        callbacks[task.taskIdentifier] = callback
        lock.unlock()
    }

    private func finish(_ taskId: Int, success: Bool) {
        lock.lock()
        let callback = callbacks.removeValue(forKey: taskId)
        lock.unlock()
        callback?(success)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        guard let url = request.url, let serverAddress = serverAddress, CustomHeaders.isUrl(url, onServer: serverAddress) else {
            // The 3xx response is then delivered to didReceive
            completionHandler(nil)
            return
        }
        completionHandler(CustomHeaders.redirected(request, from: task.originalRequest))
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse, completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        // The headers are enough, skip the body
        let statusCode = (response as? HTTPURLResponse)?.statusCode
        let isRedirect = statusCode.map { (300..<400).contains($0) } ?? true
        completionHandler(.cancel)
        finish(dataTask.taskIdentifier, success: !isRedirect)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        // No-op if a response already finished this probe
        finish(task.taskIdentifier, success: false)
    }
}
