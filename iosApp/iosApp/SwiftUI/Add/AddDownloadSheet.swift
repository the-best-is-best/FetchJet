import SwiftUI
import SharedLogic

struct AddDownloadSheet: View {
    @EnvironmentObject var store: FJStore
    @State private var showFolderPicker = false

    private var s: DashboardUiState { store.state }
    private var strings: AppLocalization { store.strings }

    var body: some View {
        let v = AddValidity(state: s, store: store)
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                AddHeader { close() }
                if let picker = s.testLink?.modelPicker, s.testLink?.url == s.inputUrl, s.linkList.isEmpty {
                    ModelPlanContent(picker: picker, showFolderPicker: $showFolderPicker)
                        .disabled(s.isLoading)
                } else {
                    AddUrlSection()
                    if s.checkingLink {
                        Text(strings.addCheckingLink)
                            .font(.fj(12, .regular))
                            .foregroundStyle(FJTheme.color.onSurfaceVariant)
                    }
                    if s.engineChoiceShown && !v.showsLinkList { AddEngineSelector() }
                    if s.canGrabPage { AddGrabCard() }
                    if v.showsLinkList {
                        AddLinkListSection()
                        if s.subtitlesOffered { AddSubtitlesCard() }
                    } else {
                        if s.detectedEngine == .bittorrent { AddTorrentSection() }
                        if s.detectedEngine == .mediaStream { AddMediaSection(validity: v) }
                    }
                    AddScheduleSection()
                    if s.detectedEngine == .httpDirect && !v.showsLinkList { AddConnectionsSection() }
                    AddAudioConvertSection(showsLinkList: v.showsLinkList)
                    if !v.showsLinkList && s.inspectedPlaylist == nil && !s.pageScanShown { AddFileNameSection() }
                    if !v.showsLinkList && s.inspectedPlaylist == nil && s.detectedEngine == .httpDirect { AddChecksumSection() }
                    AddDestinationSection(showFolderPicker: $showFolderPicker)
                    if s.detectedEngine == .bittorrent { AddLeechToggle() }
                    AddActions(validity: v, onDismiss: close)
                        .padding(.top, 6)
                }
            }
            .padding(20)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(FJTheme.color.surface.ignoresSafeArea())
        .presentationDragIndicator(.visible)
        .presentationSizing(.form.fitted(horizontal: false, vertical: true))
        .tint(FJTheme.color.primary)
        .environment(\.layoutDirection, store.isRtl ? .rightToLeft : .leftToRight)
        .sheet(isPresented: $showFolderPicker) {
            AddFolderPicker(initialPath: s.destinationPath) { path in
                store.send(DashboardUiEventOnDestinationPathChanged(path: path))
            }
            .environmentObject(store)
        }
        .overlay { AddSheetDialogs() }
        .overlay(alignment: .bottom) { FJToastHost() }
        .onAppear { autoInspect() }
        .onChange(of: s.inputUrl) { _, _ in autoInspect() }
        .onChange(of: s.detectedEngine) { _, _ in autoInspect() }
    }

    private func close() {
        store.send(DashboardUiEventOnToggleAddDialog(show: false))
    }

    private func autoInspect() {
        guard !s.inputUrl.trimmingCharacters(in: .whitespaces).isEmpty, s.linkList.isEmpty else { return }
        if s.detectedEngine == .bittorrent {
            if s.inspectedTorrentFiles.isEmpty && !s.isInspectingTorrent && s.inspectError == nil {
                store.send(DashboardUiEventOnInspectTorrentClicked.shared)
            }
        } else if s.detectedEngine == .mediaStream {
            if s.inspectedMediaQualities.isEmpty && s.inspectedPlaylist == nil && !s.isInspectingMedia
                && s.inspectMediaError == nil && s.mediaInspectionAvailable {
                store.send(DashboardUiEventOnInspectMediaClicked.shared)
            }
        }
    }
}

struct AddValidity {
    let showsLinkList: Bool
    let isUrlValid: Bool
    let isInspectionComplete: Bool
    let isInspecting: Bool
    let hasActiveError: Bool
    let activeError: String?
    let inlineError: String?
    let fullDurationHhMm: String
    let startSec: Int64
    let endSec: Int64
    let isStartAfterEnd: Bool
    let isEndExceeding: Bool
    let isStartExceeding: Bool
    let isClipRangeValid: Bool
    let clipError: String?
    let canStart: Bool

    @MainActor
    init(state s: DashboardUiState, store: FJStore) {
        showsLinkList = !s.linkList.isEmpty
        isUrlValid = !s.inputUrl.trimmingCharacters(in: .whitespaces).isEmpty
        let listInspecting = showsLinkList && s.linkList.contains { $0.isSelected && $0.isBeingInspected }
        if showsLinkList {
            isInspectionComplete = s.linkList.contains { $0.isSelected } && !listInspecting
                && !s.linkList.contains { $0.isSelected && $0.needsRetry }
        } else if s.detectedEngine == .bittorrent {
            isInspectionComplete = s.inspectedTorrentFiles.contains { $0.isSelected } && s.inspectError == nil
        } else if s.detectedEngine == .mediaStream {
            isInspectionComplete = s.inspectMediaError == nil && !s.needsFileName && !s.fileNameHasExtension && (
                (s.inspectedPlaylist?.entries.contains { $0.isSelected } ?? false)
                || s.inspectedMediaQualities.contains { $0.isSelected })
        } else {
            isInspectionComplete = !s.needsFileName
        }
        isInspecting = s.isInspectingTorrent || s.isInspectingMedia || listInspecting
        activeError = s.errorMessage ?? s.inspectError ?? s.inspectMediaError
        let cardShowsTorrentError = !showsLinkList && s.detectedEngine == .bittorrent
        let cardShowsMediaError = !showsLinkList && s.detectedEngine == .mediaStream
        inlineError = s.errorMessage ?? (cardShowsTorrentError ? nil : s.inspectError) ?? (cardShowsMediaError ? nil : s.inspectMediaError)
        hasActiveError = activeError != nil

        let range = store.host.clipRange(
            enabled: s.isClipRangeEnabled, start: s.clipStartTime, end: s.clipEndTime,
            durationSeconds: s.mediaDurationSeconds)
        fullDurationHhMm = range.fullText
        startSec = range.startSec
        endSec = range.endSec
        isStartAfterEnd = range.startAfterEnd || range.startInvalid || range.endInvalid
        isEndExceeding = range.endExceeds
        isStartExceeding = range.startExceeds
        isClipRangeValid = range.valid
        clipError = s.webmClipBlocked ? store.strings.webmClipBlocked : range.message
        if !showsLinkList && PublicModelKt.publicModelId(input: s.inputUrl) != nil {
            canStart = !s.isLoading && s.testLink?.testing != true
            return
        }
        canStart = isUrlValid && isInspectionComplete && !s.isLoading && !isInspecting && !hasActiveError && isClipRangeValid && !s.webmClipBlocked
    }
}

private struct ModelPlanContent: View {
    @EnvironmentObject var store: FJStore
    let picker: ModelPicker
    @Binding var showFolderPicker: Bool

    private func send(_ key: String) {
        let scope = key == ":download" ? picker.downloadScope : picker.scope
        store.send(DashboardUiEventOnModelChoice(scope: scope, key: key))
    }

    var body: some View {
        let rows = picker.visibleChoices
        let hf = picker.labels(locale: store.strings.localeCode)
        VStack(alignment: .leading, spacing: 10) {
            Text(picker.repository).font(.headline)
            Text(picker.revision).font(.caption.monospaced())
            ForEach(Array(rows.enumerated()), id: \.element.key) { i, row in
                if i == 0 || rows[i - 1].group != row.group {
                    Text(hf.group(name: row.group)).font(.headline)
                }
                if picker.reviewing {
                    ForEach(row.files, id: \.name) { file in
                        Text("\(file.name) · \(hf.size(bytes: file.bytes))")
                    }
                } else {
                    Button { send(row.key) } label: {
                        Label("\(row.label) · \(hf.size(bytes: row.bytes))",
                              systemImage: picker.isSelected(key: row.key) ? "checkmark.square.fill" : "square")
                    }.disabled(row.bytes == nil)
                }
            }
            Text(hf.summary(picker: picker)).font(.headline)
            if picker.reviewing {
                Button { showFolderPicker = true } label: {
                    Label(store.state.destinationPath, systemImage: "folder")
                }
                Button(hf.edit) { send(":edit") }
            }
            if let error = store.state.errorMessage {
                Text(error).foregroundStyle(FJTheme.color.error)
            }
            if store.state.isLoading {
                ProgressView()
            } else {
                Button(picker.reviewing ? store.strings.addStartDownload : hf.review) {
                    send(picker.reviewing ? ":download" : ":review")
                }.disabled(picker.plan == nil)
            }
        }
    }
}
