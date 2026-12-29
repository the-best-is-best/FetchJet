import SwiftUI
import WebKit
import SharedLogic

enum FJBrowserSession {
    static func clear(site: String) {
        let store = WKWebsiteDataStore.default()
        store.fetchDataRecords(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes()) { records in
            let matching = records.filter {
                let name = $0.displayName.lowercased()
                return name == site || site.hasSuffix("." + name) || name.hasSuffix("." + site)
            }
            if matching.isEmpty { return }
            store.removeData(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(), for: matching) {}
        }
    }
}

final class FJPageBrowser: ObservableObject {
    static let shared = FJPageBrowser()
    @Published var page: URL?

    func handle(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "fetchjet", url.host?.lowercased() == "browse" else { return false }
        let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        guard let raw = items.first(where: { $0.name == "url" })?.value,
              let target = URL(string: raw),
              let scheme = target.scheme?.lowercased(), scheme == "https" || scheme == "http" else { return true }
        page = target
        return true
    }
}

struct FJPopupReview {
    let id = UUID()
    let source: String
    let target: URL
    var origin: String {
        let port = target.port.map { ":\($0)" } ?? ""
        return (target.scheme ?? "") + "://" + (target.host ?? "") + port
    }
}

final class FJPageBrowserModel: NSObject, ObservableObject, WKNavigationDelegate, WKUIDelegate {
    @Published private(set) var siteAccess: BrowserSiteAccess?
    @Published private(set) var accessEnded = false
    @Published var settingsOpen = false

    func canUsePage(_ page: BrowserSiteAccess, inSettings: Bool) -> Bool {
        guard siteAccess === page, attached, settingsOpen == inSettings, !loading, !webView.isLoading,
              !lost, !busy, !restoring, picker == nil, bookmarks == nil, reviewedPage == nil,
              popupReview == nil, webView.window?.isKeyWindow == true, webView.hasOnlySecureContent,
              webView.configuration.websiteDataStore.isPersistent,
              UIApplication.shared.applicationState == .active, let live = webView.url?.absoluteString else { return false }
        return page.available(liveUrl: live)
    }

    func allowPage(_ page: BrowserSiteAccess, _ resource: BrowserCapability) {
        guard canUsePage(page, inSettings: true), let live = webView.url?.absoluteString,
              page.allow(capability: resource, liveUrl: live, authorized: resource.fjAuthorized) else { return }
        objectWillChange.send()
    }

    func endPageAccess(renew: Bool) {
        guard let page = siteAccess else { return }
        page.revoke()
        siteAccess = nil
        if page.used {
            settingsOpen = false
            shutDown(checkpointNeeded: false)
            webView = Self.renderer()
            loading = false
            accessEnded = true
            lost = true
        } else if renew, attached, !loading, !webView.isLoading, webView.hasOnlySecureContent,
                  let live = webView.url?.absoluteString {
            siteAccess = tabs.siteAccess(liveUrl: live)
        }
    }

    @Published var popupReview: FJPopupReview?
    @Published private(set) var desktopChoice: DesktopSiteChoice?
    @Published var reviewedPage: BrowserPageLink?
    @Published var bookmarks: BrowserBookmarks?
    @Published var picker: BrowserMediaPicker?
    @Published var failed = false
    @Published var busy = false
    private var generation = 0
    @Published var title: String = ""
    @Published var loading = true
    @Published var address: String = ""
    @Published var canBack = false
    @Published var canForward = false
    var onSent: (() -> Void)?
    var localeCode = "en"
    let tabs = BrowserTabs()
    @Published private(set) var webView: WKWebView
    @Published var lost = false
    private var attached = false
    private var restoring = false
    private var scrollWatch: NSKeyValueObservation?

    func target(from typed: String) -> URL? {
        guard let link = tabs.settings.resolve(typed: typed) else { return nil }
        return URL(string: link)
    }

    func clearTabs() -> Bool {
        guard attached, settingsOpen, tabs.clearTabs() else { return false }
        settingsOpen = false
        shutDown(checkpointNeeded: false)
        webView = Self.renderer()
        attach(request: "")
        return true
    }

    private func refreshNavigation() {
        address = webView.url?.absoluteString ?? address
        canBack = tabs.canBack
        canForward = tabs.canForward
    }

    private static func renderer() -> WKWebView {
        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        config.preferences.isElementFullscreenEnabled = true
        config.preferences.javaScriptCanOpenWindowsAutomatically = false
        config.mediaTypesRequiringUserActionForPlayback = .all
        config.websiteDataStore = .default()
        let view = WKWebView(frame: .zero, configuration: config)
        view.uiDelegate = FJDeniedWebUI.shared
        return view
    }

    override init() {
        webView = Self.renderer()
        super.init()
    }

    func toggleDesktop(_ choice: DesktopSiteChoice) {
        guard attached, !lost, !busy, !loading, picker == nil, bookmarks == nil,
              choice === desktopChoice, let target = webView.url else { return }
        checkpoint()
        guard choice.toggle(liveUrl: target.absoluteString) else { return }
        desktopChoice = nil
        closeFind()
        restoring = true
        webView.load(URLRequest(url: target, cachePolicy: .reloadIgnoringLocalCacheData))
    }

    func reviewPage() -> Bool {
        guard attached, !loading, !lost, !busy, picker == nil, bookmarks == nil,
              let live = webView.url?.absoluteString, let page = tabs.pageLink(liveUrl: live) else { return false }
        closeFind()
        reviewedPage = page
        return true
    }

    func consumePage(_ page: BrowserPageLink) -> String? {
        guard attached, !loading, !lost, !busy, picker == nil, bookmarks == nil,
              let live = webView.url?.absoluteString else { return nil }
        return page.consume(liveUrl: live)
    }

    func showFind() {
        guard attached, !loading, !lost, !busy, picker == nil, bookmarks == nil, webView.url != nil else { return }
        webView.isFindInteractionEnabled = true
        webView.findInteraction?.searchText = ""
        webView.findInteraction?.presentFindNavigator(showingReplace: false)
    }

    func closeFind() {
        guard webView.isFindInteractionEnabled else { return }
        webView.findInteraction?.searchText = ""
        webView.findInteraction?.dismissFindNavigator()
        webView.isFindInteractionEnabled = false
    }

    func attach(request: String) {
        guard !attached else { return }
        accessEnded = false
        attached = true
        let target = tabs.enter(request: request)
        restoring = !target.isEmpty && target == tabs.resumeUrl
        address = target.isEmpty ? tabs.address : target
        canBack = tabs.canBack
        canForward = tabs.canForward
        loading = !target.isEmpty
        lost = false
        webView.pageZoom = CGFloat(tabs.settings.zoom) / 100
        webView.navigationDelegate = self
        webView.uiDelegate = self
        scrollWatch = webView.scrollView.observe(\.contentOffset) { [weak self] scroll, _ in
            guard let self, !self.loading, scroll === self.webView.scrollView,
                  let url = self.webView.url?.absoluteString else { return }
            self.tabs.record(id: self.tabs.active, url: url, y: Int32(clamping: Int(scroll.contentOffset.y)))
        }
        if !target.isEmpty, let url = URL(string: target) { webView.load(URLRequest(url: url)) }
    }

    func checkpoint() {
        guard attached, !lost else { return }
        if let page = webView.url?.absoluteString, !loading {
            tabs.record(id: tabs.active, url: page, y: Int32(clamping: Int(webView.scrollView.contentOffset.y)))
        }
        tabs.save()
    }

    func change(_ action: () -> Void) {
        shutDown()
        action()
        webView = Self.renderer()
        attach(request: "")
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        guard webView === self.webView else { return }
        siteAccess?.revoke()
        siteAccess = nil
        settingsOpen = false
        popupReview = nil
        desktopChoice = nil
        reviewedPage = nil
        closeFind()
        bookmarks = nil
        dismissPicker()
        tabs.detach()
        lost = true
        loading = false
    }

    func openBookmark(_ panel: BrowserBookmarks, _ entry: BrowserBookmark) -> Bool {
        guard attached, !lost, !busy, picker == nil, bookmarks === panel,
              let target = panel.open(entry: entry), let url = URL(string: target) else { return false }
        checkpoint()
        bookmarks = nil
        restoring = false
        webView.load(URLRequest(url: url))
        return true
    }

    func revisit(_ entry: BrowserHistoryEntry) {
        guard attached, !busy, picker == nil, !lost else { return }
        checkpoint()
        guard tabs.revisit(entry: entry) else { return }
        shutDown(checkpointNeeded: false)
        webView = Self.renderer()
        attach(request: "")
    }

    func shutDown(checkpointNeeded: Bool = true) {
        guard attached else { return }
        closeFind()
        reviewedPage = nil
        if checkpointNeeded { checkpoint() }
        bookmarks = nil
        desktopChoice = nil
        popupReview = nil
        let discard = siteAccess?.used == true
        siteAccess?.revoke()
        siteAccess = nil
        attached = false
        webView.setCameraCaptureState(.none, completionHandler: nil)
        webView.setMicrophoneCaptureState(.none, completionHandler: nil)
        scrollWatch = nil
        dismissPicker()
        if !tabs.address.isEmpty {
            BrowserRequests.shared.saveScrollPosition(url: tabs.address, position: tabs.scroll)
        }
        webView.closeAllMediaPresentations(completionHandler: nil)
        webView.stopLoading()
        webView.pauseAllMediaPlayback()
        webView.navigationDelegate = nil
        webView.uiDelegate = FJDeniedWebUI.shared
        if discard { webView = Self.renderer() }
    }

    func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
        guard attached, webView === self.webView else { return }
        endPageAccess(renew: false)
        guard attached else { return }
        settingsOpen = false
        popupReview = nil
        desktopChoice = nil
        reviewedPage = nil
        closeFind()
        bookmarks = nil
        dismissPicker()
        loading = true
        refreshNavigation()
    }

    func webView(_ webView: WKWebView, didCommit navigation: WKNavigation!) {
        dismissPicker()
        refreshNavigation()
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        guard webView === self.webView, attached else { return }
        restoring = false
        if let url = webView.url?.absoluteString {
            tabs.commit(id: tabs.active, url: url)
            if siteAccess == nil && webView.hasOnlySecureContent { siteAccess = tabs.siteAccess(liveUrl: url) }
        }
        desktopChoice = tabs.desktopChoice(liveUrl: webView.url?.absoluteString ?? "")
        loading = false
        title = webView.title ?? ""
        refreshNavigation()
        restoreScrollPosition()
    }

    func webView(
        _ webView: WKWebView,
        decidePolicyFor navigationResponse: WKNavigationResponse,
        decisionHandler: @escaping (WKNavigationResponsePolicy) -> Void
    ) {
        let response = navigationResponse.response as? HTTPURLResponse
        let disposition = response?.value(forHTTPHeaderField: "Content-Disposition")?.lowercased() ?? ""
        let succeeded = (200...299).contains(response?.statusCode ?? 200)
        let isFile = navigationResponse.isForMainFrame && succeeded && (!navigationResponse.canShowMIMEType || disposition.contains("attachment"))
        guard isFile, let link = navigationResponse.response.url?.absoluteString else {
            decisionHandler(.allow)
            return
        }
        decisionHandler(.cancel)
        guard webView === self.webView, attached, !settingsOpen, tabs.settings.reviewAttachments, !restoring, !busy, picker == nil else { return }
        address = webView.backForwardList.currentItem?.url.absoluteString ?? address
        let name = navigationResponse.response.suggestedFilename ?? ""
        guard let page = webView.backForwardList.currentItem?.url.absoluteString ?? webView.url?.absoluteString else { return }
        closeFind()
        reviewedPage = nil
        popupReview = nil
        picker = BrowserMediaPicker.companion.attachment(page: page, url: link, name: name, locale: localeCode)
    }

    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction, preferences: WKWebpagePreferences,
                 decisionHandler: @escaping (WKNavigationActionPolicy, WKWebpagePreferences) -> Void) {
        guard attached, webView === self.webView else {
            decisionHandler(.cancel, preferences)
            return
        }
        if navigationAction.navigationType == .linkActivated || navigationAction.navigationType == .reload { restoring = false }
        guard navigationAction.request.url?.user == nil, navigationAction.request.url?.password == nil else {
            decisionHandler(.cancel, preferences)
            return
        }
        let scheme = navigationAction.request.url?.scheme?.lowercased() ?? ""
        if navigationAction.targetFrame?.isMainFrame == true {
            let desktop = tabs.prefersDesktop(url: navigationAction.request.url?.absoluteString ?? "")
            preferences.preferredContentMode = desktop ? .desktop : .recommended
        }
        decisionHandler(scheme == "http" || scheme == "https" || scheme == "about" ? .allow : .cancel, preferences)
    }

    private var acceptsPopup: Bool {
        attached && !settingsOpen && !loading && !lost && !restoring && !busy && picker == nil &&
            reviewedPage == nil && bookmarks == nil && webView.window?.isKeyWindow == true &&
            UIApplication.shared.applicationState == .active
    }

    private func loadPopup(_ request: FJPopupReview) {
        guard acceptsPopup, let live = webView.url?.absoluteString, live == request.source,
              let ticket = tabs.beginPopup(source: live, activated: true),
              let link = ticket.consume(liveUrl: live, target: request.target.absoluteString,
                                        method: "GET", mainFrame: true), let url = URL(string: link),
              url.absoluteString == link else { return }
        checkpoint()
        closeFind()
        webView.load(URLRequest(url: url))
    }

    func approvePopup(_ request: FJPopupReview) {
        guard popupReview?.id == request.id else { return }
        popupReview = nil
        loadPopup(request)
    }

    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration, for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        guard webView === self.webView, acceptsPopup, popupReview == nil,
              navigationAction.targetFrame == nil, navigationAction.sourceFrame.isMainFrame,
              navigationAction.request.httpMethod == "GET", navigationAction.request.httpBody == nil,
              navigationAction.request.httpBodyStream == nil,
              let source = webView.url?.absoluteString, tabs.permitsPopup(source: source),
              let target = navigationAction.request.url, target.user == nil, target.password == nil,
              let scheme = target.scheme?.lowercased(), scheme == "https" || scheme == "http",
              target.host != nil, !(webView.url?.scheme == "https" && scheme == "http") else { return nil }
        let request = FJPopupReview(source: source, target: target)
        if navigationAction.navigationType == .linkActivated {
            loadPopup(request)
        } else {
            popupReview = request
        }
        return nil
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        loading = false
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        loading = false
    }

    static func matches(_ cookie: HTTPCookie, _ url: URL) -> Bool {
        guard let host = url.host?.lowercased() else { return false }
        let domain = cookie.domain.lowercased()
        let bare = domain.hasPrefix(".") ? String(domain.dropFirst()) : domain
        guard host == bare || host.hasSuffix("." + bare) else { return false }
        if cookie.isSecure && url.scheme?.lowercased() != "https" { return false }
        let path = url.path.isEmpty ? "/" : url.path
        return path.hasPrefix(cookie.path)
    }

    func dismissPicker() {
        picker?.cancelReplacement()
        generation += 1
        picker = nil
        failed = false
        busy = false
    }

    func inspect(locale: String, index: Int32? = nil) {
        guard !busy, let page = webView.url?.absoluteString else { return }
        closeFind()
        busy = true
        generation += 1
        let ticket = generation
        webView.evaluateJavaScript(BrowserMedia.shared.script) { [weak self] value, _ in
            guard let self, self.generation == ticket else { return }
            self.busy = false
            guard self.webView.url?.absoluteString == page else { self.dismissPicker(); return }
            let raw = value as? String ?? ""
            if let index {
                if let current = self.picker, current.replacing {
                    self.busy = true
                    current.replace(index: index, currentPage: page, fresh: raw) { [weak self] ok, _ in
                        DispatchQueue.main.async {
                            guard let self, self.generation == ticket else { return }
                            self.busy = false
                            if ok?.boolValue == true {
                                self.dismissPicker()
                                self.onSent?()
                            } else { self.failed = true }
                        }
                    }
                } else if self.picker?.submit(index: index, currentPage: page, fresh: raw) == true {
                    self.dismissPicker()
                    self.onSent?()
                } else { self.failed = true }
            } else {
                self.failed = false
                self.picker = BrowserMediaPicker(page: page, raw: raw, locale: locale)
            }
        }
    }

    private func restoreScrollPosition() {
        guard let url = webView.url?.absoluteString else { return }
        guard tabs.address == url else { return }
        let saved = tabs.scroll
        if saved > 0 { restoreScroll(to: CGFloat(saved), attempt: 0) }
    }

    private func restoreScroll(to y: CGFloat, attempt: Int) {
        let scroll = webView.scrollView
        if scroll.contentSize.height >= y + scroll.bounds.height || attempt >= 30 {
            scroll.setContentOffset(CGPoint(x: 0, y: y), animated: false)
            return
        }
        let ticket = generation
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.1) { [weak self] in
            guard self?.generation == ticket else { return }
            self?.restoreScroll(to: y, attempt: attempt + 1)
        }
    }
}

private struct FJPageWebView: UIViewRepresentable {
    let model: FJPageBrowserModel

    func makeUIView(context: Context) -> WKWebView {
        model.webView.scrollView.contentInset.bottom = 80
        model.webView.scrollView.verticalScrollIndicatorInsets.bottom = 80
        return model.webView
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}
}

private struct FJSharedPage: Identifiable {
    let id = UUID()
    let link: String
}

private struct FJPageShareSheet: UIViewControllerRepresentable {
    let link: String

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: [link], applicationActivities: nil)
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

struct FJPageBrowserSheet: View {
    @Environment(\.openURL) private var openURL
    @State private var sharedPage: FJSharedPage?
    @State private var linkIssue: String?
    @EnvironmentObject var store: FJStore
    @Environment(\.scenePhase) private var phase
    @StateObject private var model = FJPageBrowserModel()
    @State private var typed = ""
    let url: URL
    let close: () -> Void

    var body: some View {
        let s = store.strings
        let links = PageLinkLabels(locale: s.localeCode)
        VStack(spacing: 0) {
            HStack {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack {
                        ForEach(model.tabs.ids, id: \.int32Value) { item in
                            let id = item.int32Value
                            Button {
                                model.change { model.tabs.select(id: id) }
                            } label: {
                                Text(String(id) + " " + model.tabs.label(id: id)).lineLimit(1).frame(maxWidth: 180, minHeight: 44)
                            }.disabled(model.tabs.active == id)
                        }
                    }
                }
                let entries = model.tabs.historyEntries()
                Menu {
                    ForEach(entries.indices, id: \.self) { index in
                        let entry = entries[index]
                        Button {
                            model.revisit(entry)
                        } label: {
                            Text(verbatim: "\u{2066}" + entry.url + "\u{2069}")
                        }
                    }
                } label: {
                    Image(systemName: "clock").frame(width: 44, height: 44)
                }
                .accessibilityLabel(model.tabs.historyTitle(locale: s.localeCode))
                .disabled(entries.isEmpty || model.lost || model.busy || model.picker != nil)
                Button { model.closeFind(); model.bookmarks = model.tabs.bookmarks() } label: {
                    Image(systemName: "bookmark").frame(width: 44, height: 44)
                }
                .accessibilityLabel(BookmarkLabels(locale: s.localeCode).title)
                .disabled(model.lost || model.busy || model.picker != nil)
                Button { model.change { model.tabs.createFromToolbar() } } label: {
                    Image(systemName: "plus").frame(width: 44, height: 44)
                }.disabled(!model.tabs.canCreate)
                Button { model.change { model.tabs.close(id: model.tabs.active) } } label: {
                    Image(systemName: "xmark.square").frame(width: 44, height: 44)
                }.accessibilityLabel(s.close)
            }.padding(.horizontal, 12)
            HStack(spacing: 8) {
                TextField(s.browserAddressHint, text: $typed)
                    .font(.fj(14))
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .keyboardType(.URL)
                    .submitLabel(.go)
                    .onSubmit {
                        if !model.lost, let target = model.target(from: typed) { model.webView.load(URLRequest(url: target)) }
                    }
                    .padding(.horizontal, 10)
                    .frame(height: 36)
                    .background(FJTheme.color.surfaceVariant, in: RoundedRectangle(cornerRadius: 10))
                    .onReceive(NotificationCenter.default.publisher(for: UITextField.textDidBeginEditingNotification)) { note in
                        let field = note.object as? UITextField
                        DispatchQueue.main.async { field?.selectAll(nil) }
                        DispatchQueue.main.asyncAfter(deadline: .now() + 0.12) {
                            if field?.isFirstResponder == true { field?.selectAll(nil) }
                        }
                    }
                Button {
                    model.closeFind()
                    model.checkpoint()
                    model.settingsOpen = true
                } label: {
                    Image(systemName: "slider.horizontal.3").frame(width: 44, height: 44)
                }
                .accessibilityLabel(BrowserSettingsLabels(locale: s.localeCode).title)
                .disabled(model.lost || model.busy || model.picker != nil)
                Button(action: close) {
                    Image(systemName: "xmark")
                        .font(.fj(15, .semibold))
                        .frame(width: 36, height: 36)
                        .background(FJTheme.color.surfaceVariant, in: Circle())
                }
                .accessibilityLabel(s.close)
            }
            .buttonStyle(.plain)
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .background(FJTheme.color.surface)
            HStack(spacing: 0) {
                Button { model.change { model.tabs.move(delta: -1) } } label: {
                    Image(systemName: "chevron.left").font(.fj(22, .semibold)).frame(maxWidth: .infinity, minHeight: 44)
                }
                .disabled(!model.canBack)
                Button { model.change { model.tabs.move(delta: 1) } } label: {
                    Image(systemName: "chevron.right").font(.fj(22, .semibold)).frame(maxWidth: .infinity, minHeight: 44)
                }
                .disabled(!model.canForward)
                if model.loading {
                    ProgressView().frame(maxWidth: .infinity, minHeight: 44)
                } else {
                    Button {
                        model.checkpoint()
                        if model.webView.url == nil, let target = model.target(from: typed) {
                            model.webView.load(URLRequest(url: target))
                        } else { model.webView.reload() }
                    } label: {
                        Image(systemName: "arrow.clockwise").font(.fj(20, .semibold)).frame(maxWidth: .infinity, minHeight: 44)
                    }.disabled(model.lost)
                }
                let site = model.desktopChoice
                Button {
                    if let site { model.toggleDesktop(site) }
                } label: {
                    Image(systemName: site?.enabled == true ? "desktopcomputer" : "display")
                        .foregroundStyle(site?.enabled == true ? FJTheme.color.primary : Color.primary)
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                .accessibilityLabel(DesktopSite.shared.label(locale: s.localeCode))
                .accessibilityAddTraits(site?.enabled == true ? .isSelected : [])
                .disabled(site == nil || model.loading || model.lost || model.busy)
                Button { model.showFind() } label: {
                    Image(systemName: "magnifyingglass").frame(maxWidth: .infinity, minHeight: 44)
                }
                .accessibilityLabel(PageFindLabels(locale: s.localeCode).title)
                .disabled(model.loading || model.lost || model.busy || model.webView.url == nil)
                Button {
                    if !model.reviewPage() { linkIssue = links.unavailable }
                } label: {
                    Image(systemName: "square.and.arrow.up").frame(maxWidth: .infinity, minHeight: 44)
                }
                .accessibilityLabel(links.share + ", " + links.external)
                .disabled(model.loading || model.lost || model.busy || model.webView.url == nil)
            }
            .buttonStyle(.plain)
            .padding(.horizontal, 12)
            .background(FJTheme.color.surface)
            Divider()
            ZStack(alignment: .bottomTrailing) {
                if model.lost {
                    VStack {
                        if model.accessEnded { Text(BrowserSiteLabels(locale: s.localeCode).ended) }
                        Button(s.retry) { model.change { model.tabs.detach() } }
                    }
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    FJPageWebView(model: model).id(ObjectIdentifier(model.webView))
                }
                Button {
                    model.inspect(locale: s.localeCode)
                } label: {
                    Image(systemName: "arrow.down.to.line")
                        .font(.fj(22, .semibold))
                        .foregroundStyle(.white)
                        .frame(width: 56, height: 56)
                        .background(FJTheme.color.primary.opacity(model.busy ? 0.6 : 1), in: Circle())
                        .shadow(radius: 4, y: 2)
                }
                .buttonStyle(.plain)
                .disabled(model.lost)
                .accessibilityLabel(s.browserDownloadMedia)
                .padding(16)
            }
        }
        .background(FJTheme.color.background.ignoresSafeArea())
        .alert(s.linkOpenTitle, isPresented: Binding(get: { model.popupReview != nil }, set: {
            if !$0 { model.popupReview = nil }
        }), presenting: model.popupReview) { request in
            Button(s.open) { model.approvePopup(request) }
            Button(s.cancel, role: .cancel) { model.popupReview = nil }
        } message: { request in
            Text(verbatim: "\u{2066}" + request.origin + "\u{2069}")
        }
        .alert(s.addLinkLabel, isPresented: Binding(get: { model.reviewedPage != nil }, set: {
            if !$0 { model.reviewedPage = nil }
        }), presenting: model.reviewedPage) { page in
            Button(links.share) {
                guard let link = model.consumePage(page) else { linkIssue = links.unavailable; return }
                sharedPage = FJSharedPage(link: link)
            }
            Button(links.external) {
                guard let link = model.consumePage(page), let target = URL(string: link),
                      target.absoluteString == link else { linkIssue = links.unavailable; return }
                openURL(target) { accepted in
                    if !accepted { linkIssue = s.errorHintTryAgain }
                }
            }
            Button(s.cancel, role: .cancel) {}
        } message: { page in
            Text(verbatim: "\u{2066}" + page.url + "\u{2069}")
        }
        .alert(s.addLinkLabel, isPresented: Binding(get: { linkIssue != nil }, set: {
            if !$0 { linkIssue = nil }
        })) {
            Button(s.close, role: .cancel) {}
        } message: { Text(linkIssue ?? "") }
        .sheet(isPresented: $model.settingsOpen) {
            FJBrowserSettings(model: model)
        }
        .sheet(item: $sharedPage) { page in FJPageShareSheet(link: page.link) }
        .sheet(isPresented: Binding(get: { model.bookmarks != nil }, set: { if !$0 { model.bookmarks = nil } })) {
            FJBookmarkSheet(model: model)
        }
        .sheet(isPresented: Binding(get: { model.picker != nil }, set: { if !$0 { model.dismissPicker() } })) {
            if let picker = model.picker {
                VStack(alignment: .leading) {
                    HStack {
                        Text(picker.replacing ? s.refreshLink : s.browserDownloadMedia).font(.headline)
                        Spacer()
                        Button(s.cancel) { model.dismissPicker() }
                    }
                    if model.failed && picker.replacing { Text(s.refreshLinkMismatch) }
                    else if model.failed || picker.incomplete { Text(picker.warning) }
                    if model.failed || picker.rows.isEmpty {
                        Button(s.retry) { model.inspect(locale: s.localeCode) }.disabled(model.busy)
                    }
                    ScrollView {
                        VStack(alignment: .leading, spacing: 12) {
                            ForEach(picker.rows, id: \.index) { row in
                                Button {
                                    model.inspect(locale: s.localeCode, index: row.index)
                                } label: {
                                    VStack(alignment: .leading) {
                                        Text(row.format + " · " + row.location + " " + row.details)
                                        Text(row.source).font(.footnote)
                                    }.frame(maxWidth: .infinity, alignment: .leading)
                                }
                                Divider()
                            }
                        }
                    }.disabled(model.busy || model.failed)
                    if !picker.replacing && !picker.attachment {
                        Button(s.browserSendPage) {
                            if picker.submitPage(currentPage: model.webView.url?.absoluteString ?? "") {
                                model.dismissPicker()
                                close()
                            } else { model.failed = true }
                        }.disabled(model.busy || model.failed)
                    }
                }.padding()
            }
        }
        .onAppear {
            model.attach(request: url.absoluteString)
            typed = model.address
            model.localeCode = s.localeCode
            model.onSent = close
        }
        .onDisappear { model.shutDown() }
        .onChange(of: phase) { _, next in
            if next != .active {
                model.popupReview = nil
                model.reviewedPage = nil
                model.closeFind()
                model.checkpoint()
                model.endPageAccess(renew: true)
                model.webView.pauseAllMediaPlayback()
                if next == .background { model.webView.closeAllMediaPresentations(completionHandler: nil) }
            }
        }
        .onChange(of: model.address) { _, value in
            typed = value
        }
    }
}

private struct FJBookmarkSheet: View {
    @EnvironmentObject var store: FJStore
    @ObservedObject var model: FJPageBrowserModel
    @State private var selected: BrowserBookmark?
    @State private var editing = false
    @State private var name = ""
    @State private var link = ""
    @State private var failed = false

    private func edit(_ item: BrowserBookmark?, panel: BrowserBookmarks) {
        selected = item
        name = item?.name ?? ""
        link = item?.url ?? panel.currentUrl
        failed = false
        editing = true
    }

    private func finish(_ ok: Bool) {
        failed = !ok
        if ok {
            model.bookmarks = model.tabs.bookmarks()
            editing = false
            selected = nil
        }
    }

    var body: some View {
        let s = store.strings
        let labels = BookmarkLabels(locale: s.localeCode)
        if let panel = model.bookmarks {
            VStack(alignment: .leading) {
                HStack {
                    Text(editing ? (selected == nil ? labels.add : labels.edit) : labels.title).font(.headline)
                    Spacer()
                    Button(s.cancel) { model.bookmarks = nil }
                }.padding(.horizontal)
                Form {
                    if failed || !panel.available { Text(labels.error).foregroundStyle(.red) }
                    if editing {
                        TextField(s.homeColumnName, text: $name)
                        TextField(s.addLinkLabel, text: $link)
                            .keyboardType(.URL).textInputAutocapitalization(.never)
                            .autocorrectionDisabled().environment(\.layoutDirection, .leftToRight)
                        Button(s.save) { finish(panel.save(entry: selected, name: name, url: link)) }
                            .disabled(name.isEmpty || link.isEmpty)
                        if let selected {
                            Button(s.remove, role: .destructive) { finish(panel.remove(entry: selected)) }
                        }
                    } else if panel.available {
                        Button(labels.add) { edit(nil, panel: panel) }
                        ForEach(panel.entries, id: \.url) { entry in
                            HStack {
                                Button {
                                    if !model.openBookmark(panel, entry) { failed = true }
                                } label: {
                                    VStack(alignment: .leading) {
                                        Text(verbatim: entry.name)
                                        Text(verbatim: "\u{2066}" + entry.url + "\u{2069}").font(.footnote)
                                    }.frame(maxWidth: .infinity, alignment: .leading)
                                }
                                Button(labels.edit) { edit(entry, panel: panel) }
                            }.buttonStyle(.borderless)
                        }
                    }
                }
            }.padding(.top)
        }
    }
}
