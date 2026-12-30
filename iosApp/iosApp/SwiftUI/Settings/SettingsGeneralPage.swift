import SwiftUI
import SharedLogic

struct SettingsGeneralPage: View {
    @EnvironmentObject var store: FJStore
    @State private var browserMode = BehaviorSettings.shared.currentLinkOpenBrowserMode()
    @State private var usageEnabled = UsageStatisticsSettings.shared.currentEnabled()
    @State private var usageSaveFailed = UsageStatisticsSettings.shared.lastSaveFailed()

    var body: some View {
        let s = store.strings
        let st = store.state
        VStack(alignment: .leading, spacing: 24) {
            SettingsGroupBox(title: s.language) {
                SettingsRow(title: s.language, subtitle: s.languageHint) {
                    languageMenu(s)
                }
            }
            SettingsGroupBox(title: s.clipboardGroup, footer: s.clipboardFooter) {
                SettingsSwitchRow(
                    title: s.watchClipboard,
                    subtitle: st.monitorClipboard ? s.watchClipboardOn : s.settingOff,
                    isOn: st.monitorClipboard
                ) { store.send(DashboardUiEventOnMonitorClipboardChanged(on: $0)) }
                SettingsDivider()
                SettingsSwitchRow(
                    title: s.alsoVideoPages,
                    subtitle: s.alsoVideoPagesHint,
                    isOn: st.clipboardVideoPages,
                    enabled: st.monitorClipboard
                ) { store.send(DashboardUiEventOnClipboardVideoPagesChanged(on: $0)) }
            }
            SettingsGroupBox(title: s.browserTitle) {
                SettingsRow(title: s.linkBrowserSetting, subtitle: s.linkBrowserSettingHint) {
                    Picker(s.linkBrowserSetting, selection: $browserMode) {
                        Text(s.linkBrowserAsk).tag(LinkOpenBrowserMode.ask)
                        Text(s.linkBrowserDefault).tag(LinkOpenBrowserMode.system)
                        Text(s.linkBrowserInApp).tag(LinkOpenBrowserMode.inApp)
                    }
                    .labelsHidden()
                    .onChange(of: browserMode) { mode in
                        BehaviorSettings.shared.setLinkOpenBrowserMode(mode: mode)
                    }
                }
            }
            SettingsGroupBox(title: s.moreStats) {
                SettingsSwitchRow(title: s.usageStatisticsSend,
                                  subtitle: usageSaveFailed ? s.usageStatisticsSaveFailed : s.usageStatisticsHint,
                                  isOn: usageEnabled) {
                    _ = UsageStatisticsSettings.shared.setEnabled(on: $0)
                    usageEnabled = UsageStatisticsSettings.shared.currentEnabled()
                    usageSaveFailed = UsageStatisticsSettings.shared.lastSaveFailed()
                }
            }
            SettingsGroupBox(title: s.appearanceGroup) {
                SettingsRow(title: s.themeTitle, subtitle: s.themeHint)
                SettingsSegments(
                    options: ["system", "light", "dark"],
                    selected: st.themeMode,
                    label: { settingsThemeLabel($0, s) },
                    onSelect: { if $0 != st.themeMode { store.send(DashboardUiEventOnThemeModeChanged(mode: $0)) } }
                )
                .padding(.horizontal, 16)
                .padding(.bottom, 14)
                SettingsDivider()
                SettingsRow(title: s.speedShownIn, subtitle: s.speedShownInHint)
                SettingsSegments(
                    options: ["MB/s", "KB/s", "Mbps", "Kbps"],
                    selected: settingsUnitKey(st.speedDisplayUnit),
                    label: { $0 },
                    onSelect: { store.send(DashboardUiEventOnSpeedDisplayUnitChanged(unit: $0)) }
                )
                .environment(\.layoutDirection, .leftToRight)
                .padding(.horizontal, 16)
                .padding(.bottom, 14)
            }
        }
    }

    private func languageMenu(_ s: AppLocalization) -> some View {
        let app = AppLanguage.shared
        let catalog = LanguageCatalog.shared
        let current = app.choice
        let langs = store.host.languages()
        let countries = catalog.countriesWithEnabledLanguages()
        let currentName = current == app.SYSTEM
            ? "\(s.systemLanguage) (\(s.languageName))"
            : (langs.first { $0.localeCode == current }?.languageName ?? current)
        return Menu {
            Button {
                if current != app.SYSTEM { store.send(DashboardUiEventOnLanguageChanged(choice: app.SYSTEM)) }
            } label: {
                if current == app.SYSTEM { Label(s.systemLanguage, systemImage: "checkmark") } else { Text(s.systemLanguage) }
            }
            Menu(s.language) {
                ForEach(countries, id: \.code) { country in
                    let options = catalog.enabledLanguagesForCountry(countryCode: country.code)
                    if options.count == 1, let single = options.first {
                        Button {
                            if single.code != current { store.send(DashboardUiEventOnLanguageChanged(choice: single.code)) }
                        } label: {
                            let label = "\(country.name) — \(single.autonym)"
                            if single.code == current { Label(label, systemImage: "checkmark") } else { Text(label) }
                        }
                    } else if options.count > 1 {
                        Menu(country.name) {
                            ForEach(options, id: \.code) { desc in
                                Button {
                                    if desc.code != current { store.send(DashboardUiEventOnLanguageChanged(choice: desc.code)) }
                                } label: {
                                    if desc.code == current { Label(desc.autonym, systemImage: "checkmark") } else { Text(desc.autonym) }
                                }
                            }
                        }
                    }
                }
            }
            Divider()
            ForEach(langs, id: \.localeCode) { lang in
                Button {
                    if lang.localeCode != current { store.send(DashboardUiEventOnLanguageChanged(choice: lang.localeCode)) }
                } label: {
                    if lang.localeCode == current { Label(lang.languageName, systemImage: "checkmark") } else { Text(lang.languageName) }
                }
            }
        } label: {
            HStack(spacing: 4) {
                Text(currentName).font(Font.fj(14, .semibold)).lineLimit(1)
                Image(systemName: "chevron.up.chevron.down").font(.fj(11, .semibold))
            }
            .foregroundStyle(FJTheme.color.primary)
        }
    }
}
