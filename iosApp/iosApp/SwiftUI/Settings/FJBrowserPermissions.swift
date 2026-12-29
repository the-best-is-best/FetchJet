import AVFoundation
import SharedLogic
import SwiftUI
import WebKit

@MainActor
final class FJDeniedWebUI: NSObject, WKUIDelegate {
    static let shared = FJDeniedWebUI()

    func webView(_ webView: WKWebView, requestMediaCapturePermissionFor origin: WKSecurityOrigin,
                 initiatedByFrame frame: WKFrameInfo, type: WKMediaCaptureType,
                 decisionHandler: @escaping (WKPermissionDecision) -> Void) {
        decisionHandler(.deny)
    }

    func webView(_ webView: WKWebView, requestDeviceOrientationAndMotionPermissionFor origin: WKSecurityOrigin,
                 initiatedByFrame frame: WKFrameInfo, decisionHandler: @escaping (WKPermissionDecision) -> Void) {
        decisionHandler(.deny)
    }
}

extension FJPageBrowserModel {
    func webView(_ webView: WKWebView, requestDeviceOrientationAndMotionPermissionFor origin: WKSecurityOrigin,
                 initiatedByFrame frame: WKFrameInfo, decisionHandler: @escaping (WKPermissionDecision) -> Void) {
        decisionHandler(.deny)
    }

    func webView(_ webView: WKWebView, requestMediaCapturePermissionFor origin: WKSecurityOrigin,
                 initiatedByFrame frame: WKFrameInfo, type: WKMediaCaptureType,
                 decisionHandler: @escaping (WKPermissionDecision) -> Void) {
        let capabilities: [BrowserCapability]
        switch type {
        case .camera: capabilities = [.camera]
        case .microphone: capabilities = [.microphone]
        case .cameraAndMicrophone: capabilities = [.camera, .microphone]
        @unknown default: decisionHandler(.deny); return
        }
        guard webView === self.webView, frame.isMainFrame, frame.webView === webView,
              let access = siteAccess, canUsePage(access, inSettings: false),
              origin.fjHTTPS == access.origin, frame.securityOrigin.fjHTTPS == access.origin,
              let live = webView.url?.absoluteString else {
            decisionHandler(.deny)
            return
        }
        let authorized = capabilities.allSatisfy { $0.fjAuthorized }
        let grant = access.handle(requester: access.origin, liveUrl: live, resources: capabilities, authorized: authorized)
        decisionHandler(grant ? .grant : .deny)
    }
}

private extension WKSecurityOrigin {
    var fjHTTPS: String? {
        guard self.protocol.lowercased() == "https", !host.isEmpty else { return nil }
        return "https://" + host.lowercased() + ":" + String(port == 0 ? 443 : port)
    }
}

extension BrowserCapability {
    fileprivate var fjMedia: AVMediaType? {
        if self == .camera { return .video }
        if self == .microphone { return .audio }
        return nil
    }

    var fjAuthorized: Bool {
        guard let media = fjMedia else { return false }
        return AVCaptureDevice.authorizationStatus(for: media) == .authorized
    }
}

struct FJBrowserPermissions: View {
    @ObservedObject var model: FJPageBrowserModel
    let labels: BrowserSiteLabels
    let cancel: String
    @State private var review: (BrowserSiteAccess, BrowserCapability)?
    @State private var requesting = false

    @ViewBuilder
    private func row(_ resource: BrowserCapability, _ page: BrowserSiteAccess) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(labels.label(capability: resource))
            if let media = resource.fjMedia, AVCaptureDevice.default(for: media) != nil {
                switch AVCaptureDevice.authorizationStatus(for: media) {
                case .authorized:
                    if page.allows(capability: resource) {
                        Text(labels.allowed).foregroundStyle(.secondary)
                    } else {
                        Button(labels.allow) { review = (page, resource) }
                            .buttonStyle(.borderless)
                            .disabled(requesting)
                    }
                case .notDetermined:
                    Button(labels.request) {
                        guard !requesting, model.canUsePage(page, inSettings: true) else { return }
                        requesting = true
                        Task { @MainActor in
                            _ = await AVCaptureDevice.requestAccess(for: media)
                            requesting = false
                        }
                    }
                    .buttonStyle(.borderless)
                    .disabled(requesting)
                default:
                    Text(labels.denied).foregroundStyle(.secondary)
                }
            } else {
                Text(labels.unavailable).foregroundStyle(.secondary)
            }
        }
    }

    var body: some View {
        Section {
            if let page = model.siteAccess {
                Text(verbatim: "\u{2066}" + page.origin + "\u{2069}").font(.callout)
                row(.camera, page)
                row(.microphone, page)
                if page.enabled {
                    Button(labels.revoke, role: .destructive) {
                        if model.siteAccess === page { model.endPageAccess(renew: true) }
                    }
                }
            } else {
                Text(labels.secure)
            }
            Text(labels.location + " · " + labels.unavailable).foregroundStyle(.secondary)
        } header: {
            Text(labels.title)
        } footer: {
            if model.siteAccess != nil { Text(labels.summary) }
        }
        .alert(review.map { labels.label(capability: $0.1) } ?? labels.title,
               isPresented: Binding(get: { review != nil }, set: { if !$0 { review = nil } }),
               presenting: review) { item in
            Button(labels.allow) { model.allowPage(item.0, item.1) }
            Button(cancel, role: .cancel) {}
        } message: { item in
            Text(verbatim: "\u{2066}" + item.0.origin + "\u{2069}\n\n" + labels.summary)
        }
    }
}
