import SharedLogic
import SwiftUI
import WebKit

@MainActor
final class FJPrivateBrowser: NSObject, ObservableObject, Identifiable, WKNavigationDelegate, WKUIDelegate {
    let id = UUID()
    let view: WKWebView
    private let session: PrivateBrowserSession
    @Published private(set) var ready = false
    @Published private(set) var ended = false
    @Published private(set) var loading = false
    @Published private(set) var failed = false
    @Published private(set) var review: PrivateAttachment?
    @Published var typed = ""

    init?(settings: BrowserSettings) {
        let storage = WKWebsiteDataStore.nonPersistent()
        guard !storage.isPersistent, storage !== WKWebsiteDataStore.default(),
              storage.httpCookieStore !== WKWebsiteDataStore.default().httpCookieStore else { return nil }
        let config = WKWebViewConfiguration()
        config.websiteDataStore = storage
        config.preferences.javaScriptCanOpenWindowsAutomatically = false
        config.allowsInlineMediaPlayback = true
        config.allowsPictureInPictureMediaPlayback = false
        config.allowsAirPlayForMediaPlayback = false
        config.mediaTypesRequiringUserActionForPlayback = .all
        let renderer = WKWebView(frame: .zero, configuration: config)
        guard renderer.configuration.websiteDataStore === storage else { return nil }
        view = renderer
        session = PrivateBrowserSession(settings: settings)
        super.init()
        view.allowsLinkPreview = false
        view.pageZoom = CGFloat(settings.zoom) / 100
        view.navigationDelegate = self
        view.uiDelegate = self
        storage.fetchDataRecords(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes()) { [weak self] records in
            guard let self, !self.ended else { return }
            guard records.isEmpty else { self.close(); return }
            storage.httpCookieStore.getAllCookies { [weak self] cookies in
                guard let self, !self.ended else { return }
                guard cookies.isEmpty else { self.close(); return }
                self.ready = true
            }
        }
    }

    func cancelReview() {
        session.cancel()
        review = nil
    }

    func close() {
        guard !ended else { return }
        ended = true
        ready = false
        session.close()
        review = nil
        typed = ""
        view.navigationDelegate = nil
        view.uiDelegate = FJDeniedWebUI.shared
        view.isHidden = true
        view.stopLoading()
        view.pauseAllMediaPlayback()
        view.closeAllMediaPresentations(completionHandler: nil)
        let storage = view.configuration.websiteDataStore
        guard !storage.isPersistent else { return }
        storage.removeData(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(), modifiedSince: .distantPast) {}
    }

    private func accepts(_ renderer: WKWebView) -> Bool {
        ready && !ended && renderer === view && !renderer.configuration.websiteDataStore.isPersistent
    }

    func go() {
        guard accepts(view), review == nil else { return }
        cancelReview()
        guard let link = session.resolve(typed: typed), let url = URL(string: link) else {
            failed = true
            return
        }
        view.load(URLRequest(url: url))
    }

    func confirm(_ item: PrivateAttachment) -> Bool {
        guard accepts(view), UIApplication.shared.applicationState == .active, view.window?.isKeyWindow == true,
              review === item, let page = view.url, page == view.backForwardList.currentItem?.url,
              session.confirm(item: item, liveUrl: page.absoluteString) else {
            cancelReview()
            failed = true
            return false
        }
        close()
        return true
    }

    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction,
                 decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        guard review == nil, accepts(webView), let frame = action.targetFrame, let url = action.request.url,
              url.user == nil, url.password == nil, session.permits(url: url.absoluteString) else {
            if accepts(webView), action.targetFrame?.isMainFrame == true {
                cancelReview()
                failed = true
            }
            decisionHandler(.cancel)
            return
        }
        if frame.isMainFrame {
            failed = false
            let source = webView.backForwardList.currentItem?.url
            let tapped = action.navigationType == .linkActivated && action.sourceFrame.isMainFrame &&
                action.request.httpMethod == "GET" && action.request.httpBody == nil &&
                action.request.httpBodyStream == nil && source != nil && source == webView.url
            session.navigate(source: source?.absoluteString ?? "", target: url.absoluteString, tappedGet: tapped)
        }
        decisionHandler(.allow)
    }

    func webView(_ webView: WKWebView, decidePolicyFor response: WKNavigationResponse,
                 decisionHandler: @escaping (WKNavigationResponsePolicy) -> Void) {
        guard review == nil, accepts(webView), let http = response.response as? HTTPURLResponse,
              let url = http.url, session.permits(url: url.absoluteString) else {
            decisionHandler(.cancel)
            return
        }
        let disposition = http.value(forHTTPHeaderField: "Content-Disposition")?.lowercased() ?? ""
        let file = !response.canShowMIMEType || disposition.contains("attachment")
        if response.isForMainFrame {
            if file {
                loading = false
                let source = webView.backForwardList.currentItem?.url?.absoluteString ?? ""
                if http.statusCode == 200 {
                    review = session.attachment(source: source, target: url.absoluteString)
                }
                if review != nil {
                    webView.endEditing(true)
                    webView.pauseAllMediaPlayback()
                } else {
                    cancelReview()
                    failed = true
                }
            } else { cancelReview() }
        }
        decisionHandler(file ? .cancel : .allow)
    }

    func webView(_ webView: WKWebView, didReceive challenge: URLAuthenticationChallenge,
                 completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        let trust = challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust
        completionHandler(accepts(webView) && trust ? .performDefaultHandling : .cancelAuthenticationChallenge, nil)
    }

    func webView(_ webView: WKWebView, requestDeviceOrientationAndMotionPermissionFor origin: WKSecurityOrigin,
                 initiatedByFrame frame: WKFrameInfo, decisionHandler: @escaping (WKPermissionDecision) -> Void) {
        decisionHandler(.deny)
    }

    func webView(_ webView: WKWebView, requestMediaCapturePermissionFor origin: WKSecurityOrigin,
                 initiatedByFrame frame: WKFrameInfo, type: WKMediaCaptureType,
                 decisionHandler: @escaping (WKPermissionDecision) -> Void) {
        decisionHandler(.deny)
    }

    func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
        guard accepts(webView) else { return }
        loading = true
    }

    func webView(_ webView: WKWebView, didReceiveServerRedirectForProvisionalNavigation navigation: WKNavigation!) {
        if accepts(webView) { cancelReview() }
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        guard accepts(webView) else { return }
        loading = false
        typed = webView.url?.absoluteString ?? ""
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        guard accepts(webView), review == nil else { return }
        loading = false
        if (error as NSError).code != NSURLErrorCancelled {
            cancelReview()
            failed = true
        }
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        self.webView(webView, didFailProvisionalNavigation: navigation, withError: error)
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        if webView === view { close() }
    }
}

private struct PrivateRenderer: UIViewRepresentable {
    let browser: FJPrivateBrowser
    func makeUIView(context: Context) -> WKWebView { browser.view }
    func updateUIView(_ uiView: WKWebView, context: Context) {}
}

struct FJPrivateEntry: View {
    let labels: PrivateBrowserLabels
    let open: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Button(action: open) { Label(labels.title, systemImage: "lock.shield") }
            Text(labels.summary).font(.footnote).foregroundStyle(.secondary)
        }
    }
}

struct FJPrivateSheet: View {
    @EnvironmentObject var store: FJStore
    @Environment(\.scenePhase) private var phase
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var browser: FJPrivateBrowser
    let sent: () -> Void

    var body: some View {
        let s = store.strings
        let labels = PrivateBrowserLabels(locale: s.localeCode)
        VStack(spacing: 8) {
            HStack {
                Label(labels.title, systemImage: "lock.shield.fill").font(.headline)
                Spacer()
                Button(s.close) { browser.close(); dismiss() }.frame(minHeight: 44)
            }
            .padding(.horizontal)
            if browser.ended {
                Text(labels.unavailable).padding()
            } else if !browser.ready {
                ProgressView()
            } else {
                ZStack {
                    VStack(spacing: 8) {
                        HStack {
                            Button { browser.view.goBack() } label: {
                                Image(systemName: "chevron.backward").frame(width: 44, height: 44)
                            }.disabled(!browser.view.canGoBack).accessibilityLabel(s.back)
                            TextField(s.browserAddressHint, text: $browser.typed)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .keyboardType(.URL)
                                .submitLabel(.go)
                                .textFieldStyle(.roundedBorder)
                                .environment(\.layoutDirection, .leftToRight)
                                .onSubmit { browser.go() }
                            Button { browser.go() } label: {
                                Image(systemName: "arrow.forward.circle.fill").frame(width: 44, height: 44)
                            }.accessibilityLabel(s.open)
                        }
                        .padding(.horizontal, 8)
                        if browser.loading { ProgressView().controlSize(.small) }
                        if browser.failed { Text(labels.blocked).font(.footnote).padding(.horizontal) }
                        PrivateRenderer(browser: browser)
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                            .overlay {
                                if browser.view.url == nil && !browser.loading {
                                    Text(labels.summary).foregroundStyle(.secondary).padding().allowsHitTesting(false)
                                }
                            }
                    }
                    .opacity(phase == .active && browser.review == nil ? 1 : 0)
                    .disabled(phase != .active || browser.review != nil)
                    .accessibilityHidden(phase != .active || browser.review != nil)
                    if phase == .active, let item = browser.review {
                        ScrollView {
                            VStack(alignment: .leading, spacing: 16) {
                                Text(s.addDialogTitle).font(.title2.bold())
                                Text(labels.warning)
                                Text(verbatim: item.url)
                                    .font(.body.monospaced())
                                    .environment(\.layoutDirection, .leftToRight)
                                    .fixedSize(horizontal: false, vertical: true)
                                Button(s.open) {
                                    if browser.confirm(item) { dismiss(); sent() }
                                }.buttonStyle(.borderedProminent)
                                Button(s.cancel, role: .cancel) { browser.cancelReview() }
                                    .frame(minHeight: 44)
                            }.padding()
                        }
                    }
                }
            }
            if browser.ended || !browser.ready { Spacer(minLength: 0) }
        }
        .background(FJTheme.color.surface.ignoresSafeArea())
        .privacySensitive()
        .onChange(of: phase) { next in
            if next != .active {
                browser.view.pauseAllMediaPlayback()
                browser.cancelReview()
            }
            if next == .background { browser.close(); dismiss() }
        }
        .onDisappear { browser.close() }
    }
}

private struct FJPrivateEntryPreview: PreviewProvider {
    static var previews: some View {
        Form {
            FJPrivateEntry(labels: PrivateBrowserLabels(locale: "en")) {}
            FJPrivateEntry(labels: PrivateBrowserLabels(locale: "ar")) {}
                .environment(\.layoutDirection, .rightToLeft)
        }
    }
}
