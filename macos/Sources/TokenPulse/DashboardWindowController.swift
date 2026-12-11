import AppKit
import WebKit

/// The full dashboard in a WKWebView. The web view is created when the window opens and torn down when it
/// closes, so its WebContent process and memory go away with it.
final class DashboardWindowController: NSWindowController, NSWindowDelegate {
    private var webView: WKWebView?
    private let onClose: () -> Void

    init(handshake: Handshake, onClose: @escaping () -> Void) {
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
        load(handshake: handshake)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) is not supported")
    }

    private func load(handshake: Handshake) {
        guard let window else { return }
        let config = WKWebViewConfiguration()
        // Nothing persists between launches; the token cookie only lives for this window.
        config.websiteDataStore = .nonPersistent()
        let web = WKWebView(frame: window.contentLayoutRect, configuration: config)
        web.autoresizingMask = [.width, .height]
        window.contentView = web
        webView = web

        let url = handshake.baseURL.appendingPathComponent("overview")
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

    func windowWillClose(_ notification: Notification) {
        webView?.stopLoading()
        webView?.removeFromSuperview()
        webView = nil
        window?.contentView = nil
        onClose()
    }
}
