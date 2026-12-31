//
//  ServerMediaSchemeHandler.swift
//  App
//

import Foundation
import WebKit

/// Serves `abs-server://localhost/<path>` from the active server, adding the token and custom headers.
/// Everything here runs on the main thread.
final class ServerMediaSchemeHandler: NSObject, WKURLSchemeHandler, URLSessionDataDelegate {
    static let scheme = "abs-server"

    private struct Transfer {
        let schemeTask: WKURLSchemeTask
        let dataTask: URLSessionDataTask
        var responded: Bool
    }

    private var transfers: [Int: Transfer] = [:]

    private lazy var session: URLSession = {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 60
        return URLSession(configuration: config, delegate: self, delegateQueue: .main)
    }()

    // MARK: - WKURLSchemeHandler

    func webView(_ webView: WKWebView, start urlSchemeTask: WKURLSchemeTask) {
        let request = urlSchemeTask.request
        let method = request.httpMethod ?? "GET"
        guard method == "GET" || method == "HEAD" else {
            reply(urlSchemeTask, status: 405)
            return
        }
        guard let config = Store.serverConfig else {
            reply(urlSchemeTask, status: 502)
            return
        }
        let address = config.address
        let token = config.token

        guard let url = request.url,
              let target = Self.targetUrl(for: url, address: address),
              CustomHeaders.isUrl(target, onServer: address) else {
            AbsLogger.error(message: "Server media request rejected: invalid path")
            reply(urlSchemeTask, status: 400)
            return
        }

        var outgoing = URLRequest(url: target)
        outgoing.httpMethod = method
        if let accept = request.value(forHTTPHeaderField: "Accept") {
            outgoing.setValue(accept, forHTTPHeaderField: "Accept")
        }
        outgoing.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        CustomHeaders.apply(to: &outgoing)

        let dataTask = session.dataTask(with: outgoing)
        transfers[dataTask.taskIdentifier] = Transfer(schemeTask: urlSchemeTask, dataTask: dataTask, responded: false)
        dataTask.resume()
    }

    func webView(_ webView: WKWebView, stop urlSchemeTask: WKURLSchemeTask) {
        // WebKit must not get callbacks on a stopped task
        guard let entry = transfers.first(where: { $0.value.schemeTask === urlSchemeTask }) else { return }
        transfers.removeValue(forKey: entry.key)
        entry.value.dataTask.cancel()
    }

    // MARK: - URLSessionDataDelegate

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse, completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        let id = dataTask.taskIdentifier
        guard let transfer = transfers[id] else {
            completionHandler(.cancel)
            return
        }
        // Redirects cannot be passed on to the web view
        guard let http = response as? HTTPURLResponse, !(300...399).contains(http.statusCode) else {
            transfers.removeValue(forKey: id)
            AbsLogger.error(message: "Server media request ended with a redirect or no response")
            reply(transfer.schemeTask, status: 502)
            completionHandler(.cancel)
            return
        }

        var headers: [String: String] = [:]
        for name in ["Content-Type", "Cache-Control", "ETag"] {
            if let value = http.value(forHTTPHeaderField: name) {
                headers[name] = value
            }
        }
        // A decoded body does not have the server's Content-Length
        if http.value(forHTTPHeaderField: "Content-Encoding") == nil,
           let length = http.value(forHTTPHeaderField: "Content-Length") {
            headers["Content-Length"] = length
        }
        headers["Access-Control-Allow-Origin"] = "*"

        guard let url = transfer.schemeTask.request.url,
              let outgoing = HTTPURLResponse(url: url, statusCode: http.statusCode, httpVersion: "HTTP/1.1", headerFields: headers) else {
            transfers.removeValue(forKey: id)
            reply(transfer.schemeTask, status: 502)
            completionHandler(.cancel)
            return
        }
        transfer.schemeTask.didReceive(outgoing)
        transfers[id]?.responded = true
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard let transfer = transfers[dataTask.taskIdentifier] else { return }
        transfer.schemeTask.didReceive(data)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard let transfer = transfers.removeValue(forKey: task.taskIdentifier) else { return }
        guard let error = error else {
            transfer.schemeTask.didFinish()
            return
        }
        // The error text can include the URL with its query, so log only the code
        let code = (error as NSError).code
        let path = transfer.schemeTask.request.url?.path ?? ""
        AbsLogger.error(message: "Server media request failed (code \(code)) for \(path)")
        if transfer.responded {
            transfer.schemeTask.didFailWithError(error)
        } else {
            reply(transfer.schemeTask, status: 502)
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        var next = CustomHeaders.redirected(request, from: task.originalRequest)
        // A redirect that stays on the server keeps the same Authorization value as the first request
        if let url = request.url,
           let address = Store.serverConfig?.address,
           CustomHeaders.isUrl(url, onServer: address),
           let authorization = task.originalRequest?.value(forHTTPHeaderField: "Authorization") {
            next.setValue(authorization, forHTTPHeaderField: "Authorization")
        }
        completionHandler(next)
    }

    // MARK: - Helpers

    /// The server URL for a scheme request, or nil if it would leave the server address
    private static func targetUrl(for url: URL, address: String) -> URL? {
        let prefix = "\(scheme)://localhost"
        let raw = url.absoluteString
        guard raw.hasPrefix(prefix) else { return nil }
        var rest = String(raw.dropFirst(prefix.count))
        if let hash = rest.firstIndex(of: "#") {
            rest = String(rest[..<hash])
        }
        let pathEnd = rest.firstIndex(of: "?") ?? rest.endIndex
        let path = String(rest[..<pathEnd])
        let suffix = String(rest[pathEnd...])

        guard path.hasPrefix("/"), !path.hasPrefix("//"), !path.contains("\\"), !path.lowercased().contains("%5c") else {
            return nil
        }
        for segment in path.split(separator: "/", omittingEmptySubsequences: false).dropFirst() {
            // Reject encoded dot segments too
            guard let decoded = String(segment).removingPercentEncoding else { return nil }
            if decoded == "." || decoded == ".." || decoded.contains("/") || decoded.contains("\\") {
                return nil
            }
        }

        var base = address
        while base.hasSuffix("/") {
            base.removeLast()
        }
        return URL(string: base + path + suffix)
    }

    private func reply(_ schemeTask: WKURLSchemeTask, status: Int) {
        guard let url = schemeTask.request.url,
              let response = HTTPURLResponse(url: url, statusCode: status, httpVersion: "HTTP/1.1", headerFields: ["Content-Length": "0", "Access-Control-Allow-Origin": "*"]) else {
            schemeTask.didFailWithError(URLError(.badURL))
            return
        }
        schemeTask.didReceive(response)
        schemeTask.didFinish()
    }
}
