import SwiftUI
import SharedLogic

struct AddScheduleSection: View {
    @EnvironmentObject var store: FJStore
    @State private var showTime = false
    @State private var dayOffset: Int32 = 0
    @State private var hourText = "09"
    @State private var minuteText = "00"
    @State private var isPm = false
    @State private var width: CGFloat = 0
    @FocusState private var focusedField: AddTimeField.Kind?
    @State private var timeError: String?

    var body: some View {
        let strings = store.strings
        let start = store.state.scheduleStartMs
        VStack(alignment: .leading, spacing: 8) {
            AddLabel(text: strings.whenToStart)
            AddChipRow {
                AddChoiceChip(label: strings.scheduleNow, selected: start == 0 && !showTime) {
                    showTime = false
                    store.send(DashboardUiEventOnScheduleChanged(epochMs: 0))
                }
                AddChoiceChip(label: strings.scheduleIn30Min, selected: false) {
                    showTime = false
                    store.send(DashboardUiEventOnScheduleChanged(epochMs: LocalClockKt.currentEpochMs() + 30 * 60_000))
                }
                AddChoiceChip(label: strings.scheduleIn1Hour, selected: false) {
                    showTime = false
                    store.send(DashboardUiEventOnScheduleChanged(epochMs: LocalClockKt.currentEpochMs() + 60 * 60_000))
                }
                AddChoiceChip(label: strings.scheduleAtTime, selected: showTime) {
                    if !showTime {
                        let c = Calendar.current.dateComponents([.hour, .minute], from: Date())
                        let h24 = c.hour ?? 0
                        hourText = twoDigits(h24 % 12 == 0 ? 12 : h24 % 12)
                        minuteText = twoDigits(c.minute ?? 0)
                        isPm = h24 >= 12
                        dayOffset = 0
                        timeError = nil
                    }
                    showTime = true
                }
            }
            if showTime {
                Text(strings.scheduleDayLabel)
                    .font(FJTheme.font.small)
                    .foregroundStyle(FJTheme.color.onSurfaceVariant)
                AddChipRow {
                    let days: [(Int32, String)] = [
                        (0, strings.scheduleToday), (1, strings.scheduleTomorrow), (2, strings.scheduleIn2Days),
                        (3, strings.scheduleIn3Days), (7, strings.scheduleInAWeek)
                    ]
                    ForEach(days, id: \.0) { d, label in
                        AddChoiceChip(label: label, selected: dayOffset == d) { dayOffset = d }
                    }
                }
                timeRow(strings)
                if let timeError {
                    Text(timeError).font(FJTheme.font.small).foregroundStyle(FJTheme.color.error)
                }
            }
            if start > 0 {
                Text("🕑 \(strings.scheduleStartsAt(time: LocalClockKt.formatLocalSchedule(epochMs: start, nowMs: LocalClockKt.currentEpochMs())))")
                    .font(.fj(12, .semibold))
                    .foregroundStyle(FJTheme.color.primary)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 6)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(FJTheme.color.primaryContainer.opacity(0.45), in: RoundedRectangle(cornerRadius: 8))
            }
        }
    }

    private func timeRow(_ strings: AppLocalization) -> some View {
        let compact = width < 420
        return VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .bottom, spacing: 0) {
                AddTimeField(label: strings.scheduleHourLabel, text: $hourText, kind: .hour, focus: $focusedField)
                    .frame(width: compact ? 72 : 80)
                Text(" : ")
                    .font(.fj(16, .bold))
                    .foregroundStyle(FJTheme.color.onSurface)
                    .padding(.bottom, 10)
                AddTimeField(label: strings.scheduleMinuteLabel, text: $minuteText, kind: .minute, focus: $focusedField)
                    .frame(width: compact ? 72 : 80)
                HStack(spacing: 4) {
                    AddChoiceChip(label: strings.scheduleAm, selected: !isPm) { isPm = false }
                    AddChoiceChip(label: strings.schedulePm, selected: isPm) { isPm = true }
                }
                .padding(.leading, 8)
                .padding(.bottom, 8)
                if !compact {
                    Button(strings.scheduleSet) { setTime() }
                        .font(.fj(12, .bold))
                        .buttonStyle(.borderedProminent)
                        .padding(.leading, 10)
                        .padding(.bottom, 6)
                }
            }
            if compact {
                Button {
                    setTime()
                } label: {
                    Text(strings.scheduleSetTime)
                        .font(.fj(12, .bold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 4)
                }
                .buttonStyle(.borderedProminent)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
    }

    private func twoDigits(_ value: Int) -> String {
        value < 10 ? "0\(value)" : "\(value)"
    }

    private func setTime() {
        focusedField = nil
        let h12 = min(max(Int(hourText) ?? 12, 1), 12)
        let minute = min(max(Int(minuteText) ?? 0, 0), 59)
        hourText = twoDigits(h12)
        minuteText = twoDigits(minute)
        let hour = h12 % 12 + (isPm ? 12 : 0)
        let now = LocalClockKt.currentEpochMs()
        let at = LocalClockKt.localTimeOnDayEpochMs(dayOffset: dayOffset, hour: Int32(hour), minute: Int32(minute), nowMs: now)
        if at <= now {
            timeError = store.strings.scheduleTimePassed
        } else {
            timeError = nil
            store.send(DashboardUiEventOnScheduleChanged(epochMs: at))
        }
    }
}

private struct AddTimeField: View {
    enum Kind: Hashable {
        case hour, minute
    }

    let label: String
    @Binding var text: String
    let kind: Kind
    var focus: FocusState<Kind?>.Binding

    var body: some View {
        let focused = focus.wrappedValue == kind
        VStack(alignment: .leading, spacing: 5) {
            Text(label)
                .font(.fj(11, .semibold))
                .foregroundStyle(focused ? FJTheme.color.primary : FJTheme.color.onSurfaceVariant)
                .lineLimit(1)
            TextField("", text: $text)
                .font(.fj(16, .medium))
                .foregroundStyle(FJTheme.color.onSurface)
                .multilineTextAlignment(.center)
                .keyboardType(.numberPad)
                .focused(focus, equals: kind)
                .padding(.vertical, 10)
                .background(FJTheme.color.surfaceVariant.opacity(0.45), in: RoundedRectangle(cornerRadius: 12))
                .overlay(
                    RoundedRectangle(cornerRadius: 12)
                        .stroke(focused ? FJTheme.color.primary : FJTheme.color.outlineVariant.opacity(0.7), lineWidth: focused ? 1.5 : 1)
                )
                .accessibilityLabel(label)
                .onChange(of: focused) { _, isFocused in
                    guard isFocused else { return }
                    DispatchQueue.main.async {
                        UIApplication.shared.sendAction(#selector(UIResponderStandardEditActions.selectAll(_:)), to: nil, from: nil, for: nil)
                    }
                }
                .onChange(of: text) { _, value in
                    let digits = String(value.compactMap { $0.wholeNumberValue }.map { String($0) }.joined().suffix(2))
                    if digits != value { text = digits }
                }
        }
    }
}

struct AddConnectionsSection: View {
    @EnvironmentObject var store: FJStore
    var body: some View {
        let s = store.state
        let strings = store.strings
        VStack(alignment: .leading, spacing: 8) {
            AddLabel(text: strings.addConnectionsTitle)
            AddChipRow {
                AddChoiceChip(
                    label: s.defaultConnections > 0 ? strings.connectionsAutoWithDefault(n: s.defaultConnections) : strings.connectionsAuto,
                    selected: s.selectedConnections == 0
                ) { store.send(DashboardUiEventOnConnectionsChanged(connections: 0)) }
                ForEach([Int32(1), 4, 8, 16, 32], id: \.self) { n in
                    AddChoiceChip(label: "\(n)", selected: s.selectedConnections == n) {
                        store.send(DashboardUiEventOnConnectionsChanged(connections: n))
                    }
                }
            }
        }
    }
}
