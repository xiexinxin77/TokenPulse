import AppKit
import WebKit

/// The full dashboard in a WKWebView. The web view is created when the window opens and torn down when it
/// closes, so its WebContent process and memory go away with it.
final class DashboardWindowController: NSWindowController, NSWindowDelegate {
    private var webView: WKWebView?
    private let baseURL: URL
    private let onClose: () -> Void

    /// `path` is a dashboard route relative to the backend, e.g. "overview" or "overview?anomaly=<id>".
    init(handshake: Handshake, path: String = "overview", onClose: @escaping () -> Void) {
        self.baseURL = handshake.baseURL
        self.onClose = onClose
        let window = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 1280, height: 820),
            styleMask: [.titled, .closable, .miniaturizable, .resizable],
            backing: .buffered,
            defer: false)
        window.title = "TokenPulse"
        window.minSize = NSSize(width: 960, height: 640)
        window.isReleasedWhenClosed = false
        window.center()
        window.setFrameAutosaveName("TokenPulseDashboard")
        super.init(window: window)
        window.delegate = self
        load(handshake: handshake, path: path)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) is not supported")
    }

    private func load(handshake: Handshake, path: String) {
        guard let window else { return }
        let config = WKWebViewConfiguration()
        // Nothing persists between launches; the token cookie only lives for this window.
        config.websiteDataStore = .nonPersistent()
        let web = WKWebView(frame: window.contentLayoutRect, configuration: config)
        web.autoresizingMask = [.width, .height]
        window.contentView = web
        webView = web

        let url = Self.url(base: handshake.baseURL, path: path)
        let cookie = HTTPCookie(properties: [
            .originURL: handshake.baseURL,
            .path: "/",
            .name: "tp_token",
            .value: handshake.token,
        ])
        if let cookie {
            config.websiteDataStore.httpCookieStore.setCookie(cookie) { [weak web] in
                web?.load(URLRequest(url: url))
            }
        } else {
            web.load(URLRequest(url: url))
        }
    }

    func reload() {
        webView?.reload()
    }

    func open(path: String) {
        webView?.load(URLRequest(url: Self.url(base: baseURL, path: path)))
    }

    private static func url(base: URL, path: String) -> URL {
        URL(string: path, relativeTo: base)?.absoluteURL ?? base.appendingPathComponent("overview")
    }

    func windowWillClose(_ notification: Notification) {
        webView?.stopLoading()
        webView?.removeFromSuperview()
        webView = nil
        window?.contentView = nil
        onClose()
    }
}
