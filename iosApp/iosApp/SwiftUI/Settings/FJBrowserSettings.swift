import SwiftUI
import SharedLogic
import WebKit

struct FJBrowserSettings: View {
    @EnvironmentObject var store: FJStore
    @ObservedObject var model: FJPageBrowserModel
    @State private var privateBrowser: FJPrivateBrowser?
    @State private var unavailable = false
    @State private var confirm = false
    @State private var failed = false
    @State private var browserMode = BehaviorSettings.shared.currentLinkOpenBrowserMode()

    private var value: BrowserSettings { model.tabs.settings }
    private var liveURL: String { model.webView.url?.absoluteString ?? "" }

    private func save(engine: String? = nil, home: Bool? = nil, zoom: Int32? = nil,
                      restore: Bool? = nil, popups: Bool? = nil, attachments: Bool? = nil,
                      thirdPartyCookies: Bool? = nil, filterRequests: Bool? = nil) {
        let next = BrowserSettings(
            engine: engine ?? value.engine, searchHome: home ?? value.searchHome,
            zoom: zoom ?? value.zoom, restoreTabs: restore ?? value.restoreTabs,
            blockPopups: popups ?? value.blockPopups, reviewAttachments: attachments ?? value.reviewAttachments,
            thirdPartyCookies: thirdPartyCookies ?? value.thirdPartyCookies,
            filterRequests: filterRequests ?? value.filterRequests
        )
        guard model.settingsOpen, model.tabs.updateSettings(value: next) else {
            failed = true
            return
        }
        if zoom != nil { model.webView.pageZoom = CGFloat(next.zoom) / 100 }
        if filterRequests != nil { applyContentRules(enabled: next.filterRequests) }
        model.objectWillChange.send()
    }

    private func applyContentRules(enabled: Bool) {
        let store = model.webView.configuration.userContentController
        let ruleId = "fetchjet-browser-filter"
        store.removeAllContentRuleLists()
        guard enabled else { return }
        let domains = BrowserFilterListStore.shared.effectiveDomains()
        let rules: [[String: Any]] = domains.map { domain in
            [
                "trigger": ["url-filter": ".*", "if-domain": ["*" + domain], "load-type": ["third-party"]],
                "action": ["type": "block"]
            ]
        }
        guard let data = try? JSONSerialization.data(withJSONObject: rules),
              let json = String(data: data, encoding: .utf8) else { return }
        WKContentRuleListStore.default().compileContentRuleList(forIdentifier: ruleId, encodedContentRuleList: json) { list, _ in
            if let list { DispatchQueue.main.async { store.add(list) } }
        }
    }

    private func privacySection(labels: BrowserSettingsLabels, privacy: PrivateBrowserLabels) -> some View {
        Section(labels.privacy) {
            FJPrivateEntry(labels: privacy) {
                guard model.settingsOpen, model.siteAccess?.enabled != true, privateBrowser == nil, !model.busy, !model.lost else { return }
                guard let browser = FJPrivateBrowser(settings: value) else {
                    unavailable = true
                    return
                }
                unavailable = false
                model.webView.pauseAllMediaPlayback()
                privateBrowser = browser
            }
            .disabled(model.siteAccess?.enabled == true)
            if model.siteAccess?.enabled == true {
                Button(labels.permissions.revoke, role: .destructive) { model.endPageAccess(renew: true) }
            }
            if unavailable { Text(privacy.unavailable).font(.footnote) }
            Toggle(labels.popups, isOn: Binding(get: { value.blockPopups }, set: { save(popups: $0) }))
            if value.blockPopups, let site = model.tabs.popupSite(liveUrl: liveURL) {
                Toggle(isOn: Binding(get: { model.tabs.popupException(site: site) }, set: { _ in
                    if model.tabs.togglePopupException(site: site, liveUrl: liveURL) {
                        model.objectWillChange.send()
                    } else { failed = true }
                })) {
                    VStack(alignment: .leading) {
                        Text(labels.exception)
                        Text(verbatim: "\u{2066}" + site + "\u{2069}").font(.footnote).foregroundStyle(.secondary)
                    }
                }
            }
            Toggle(labels.cookies, isOn: Binding(get: { value.thirdPartyCookies }, set: { save(thirdPartyCookies: $0) }))
            let extraCount = BrowserFilterListStore.shared.domainCount.value as? Int32 ?? 0
            let blockedCount = (BrowserBlockingStats.shared.totalBlocked.value as? Int64) ?? 0
            Toggle(isOn: Binding(get: { value.filterRequests }, set: { save(filterRequests: $0) })) {
                VStack(alignment: .leading) {
                    Text(labels.filter)
                    Text(verbatim: BrowserFilter.shared.domains.joined(separator: ", ") + (extraCount > 0 ? " (+\(extraCount))" : ""))
                        .font(.footnote).foregroundStyle(.secondary)
                }
            }
            if value.filterRequests || blockedCount > 0 {
                HStack {
                    Text(labels.blocked)
                    Spacer()
                    Text(String(blockedCount)).foregroundStyle(.secondary)
                    if blockedCount > 0 {
                        Button(store.strings.delete_) {
                            BrowserBlockingStats.shared.reset()
                            model.objectWillChange.send()
                        }
                        .buttonStyle(.borderless)
                    }
                }
            }
        }
    }

    var body: some View {
        let s = store.strings
        let labels = BrowserSettingsLabels(locale: s.localeCode)
        let privacy = PrivateBrowserLabels(locale: s.localeCode)
        NavigationStack {
            Form {
                Section {
                    Picker(labels.search, selection: Binding(get: { value.engine }, set: { save(engine: $0) })) {
                        ForEach(value.engines, id: \.self) { name in Text(verbatim: name).tag(name) }
                    }
                    Toggle(labels.home, isOn: Binding(get: { value.searchHome }, set: { save(home: $0) }))
                    Picker(labels.zoom, selection: Binding(get: { value.zoom }, set: { save(zoom: $0) })) {
                        ForEach(value.zoomLevels, id: \.int32Value) { percent in
                            Text(verbatim: String(percent.int32Value) + "%").tag(percent.int32Value)
                        }
                    }
                }
                Section {
                    Picker(s.linkBrowserSetting, selection: $browserMode) {
                        Text(s.linkBrowserAsk).tag(LinkOpenBrowserMode.ask)
                        Text(s.linkBrowserDefault).tag(LinkOpenBrowserMode.system)
                        Text(s.linkBrowserInApp).tag(LinkOpenBrowserMode.inApp)
                    }
                    .onChange(of: browserMode) { mode in
                        BehaviorSettings.shared.setLinkOpenBrowserMode(mode: mode)
                    }
                } footer: {
                    Text(s.linkBrowserSettingHint)
                }
                privacySection(labels: labels, privacy: privacy)
                FJBrowserPermissions(model: model, labels: labels.permissions, cancel: s.cancel)
                // Keep the existing extension connection/revocation controls,
                // now reached exclusively from browser settings.
                Section {
                    BrowserConnectionsSettings()
                }
                Section {
                    Toggle(labels.attachments, isOn: Binding(get: { value.reviewAttachments }, set: { save(attachments: $0) }))
                    Toggle(labels.restore, isOn: Binding(get: { value.restoreTabs }, set: { save(restore: $0) }))
                    Button(labels.clearTabs, role: .destructive) { confirm = true }
                }
            }
            .tint(FJTheme.color.primary)
            .navigationTitle(labels.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button(s.done) { model.settingsOpen = false }
                }
            }
            .sheet(item: $privateBrowser) { browser in
                FJPrivateSheet(browser: browser) {
                    model.settingsOpen = false
                    model.onSent?()
                }
            }
            .alert(labels.clearTabs, isPresented: $confirm) {
                Button(s.delete_, role: .destructive) { failed = !model.clearTabs() }
                Button(s.cancel, role: .cancel) {}
            } message: { Text(labels.kept) }
            .alert(labels.failure, isPresented: $failed) {
                Button(s.close, role: .cancel) {}
            }
        }
        .environment(\.layoutDirection, store.isRtl ? .rightToLeft : .leftToRight)
    }
}
