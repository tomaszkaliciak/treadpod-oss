import SwiftUI

/// The run screen. Before a run: find the watch, then pick a starting speed and start on the watch.
/// During a run: a dark big-number dashboard. Zone color is used only for heart rate.
struct RunView: View {
    @State var model: RunModel
    let store: RunStore
    @State private var showInspector = false
    @State private var showHistory = false
    @State private var showSummary = false
    @State private var showSettings = false
    @State private var showShortcutSetup = false
    @State private var confirmEnd = false
    @State private var showIntervals = false
    @State private var voice = IntervalVoice()
    @AppStorage(CorosAppLauncher.shortcutAddedKey) private var shortcutAdded = false
    @AppStorage(SettingsKey.maxHeartRate) private var maxHeartRate = HeartRateZones.defaultMaxHeartRate
    @AppStorage(SettingsKey.presetMinimum) private var presetMinimum = SpeedPresets.standard.minimum
    @AppStorage(SettingsKey.presetMaximum) private var presetMaximum = SpeedPresets.standard.maximum
    @AppStorage(SettingsKey.presetStep) private var presetStep = SpeedPresets.standard.step
    @AppStorage(SettingsKey.restSpeed) private var restSpeed = SpeedPresets.defaultRestSpeed
    @AppStorage(SettingsKey.usePiPod) private var usePiPod = false
    @AppStorage(SettingsKey.showIncline) private var showIncline = true
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @Environment(\.scenePhase) private var scenePhase

    private var isLandscape: Bool { verticalSizeClass == .compact }
    private var isActive: Bool { model.phase == .recording || model.phase == .paused }
    private var zones: HeartRateZones { HeartRateZones(maxHeartRate: maxHeartRate) }
    private var zone: Int? { model.heartRate.map { zones.zone(for: $0) } }
    private var zoneColor: Color { Theme.accent(forZone: zone) }

    private var isAttached: Bool {
        if case .attached = model.linkState { true } else { false }
    }

    private var presets: [Double] {
        SpeedPresets(minimum: presetMinimum, maximum: presetMaximum, step: presetStep).values
    }

    /// Open COROS works once the shortcut is added, or if COROS can be opened directly.
    private var canOpenCoros: Bool { shortcutAdded || CorosAppLauncher.directURL != nil }

    var body: some View {
        ZStack {
            Theme.background.ignoresSafeArea()
            switch model.phase {
            case .waiting where !isAttached: ScrollView { findingWatch }.scrollBounceBehavior(.basedOnSize)
            case .waiting, .finished: ScrollView { readyScreen }.scrollBounceBehavior(.basedOnSize)
            case .recording, .paused: dashboard
            }
        }
        .foregroundStyle(.white)
        .preferredColorScheme(.dark)
        .animation(.easeInOut(duration: 0.6), value: zone)
        .animation(.easeInOut(duration: 0.3), value: model.phase)
        .sheet(isPresented: $showInspector) { WatchInspectorView() }
        .sheet(isPresented: $showHistory) { RunHistoryView(store: store) }
        .sheet(isPresented: $showIntervals) {
            IntervalSetupView(startsNow: isActive) { model.startIntervals($0) }
        }
        .onChange(of: model.intervalAnnouncement) { _, announcement in
            if let announcement { voice.say(announcement.text) }
        }
        .sensoryFeedback(.warning, trigger: model.intervalAnnouncement)
        .sensoryFeedback(.impact(weight: .medium, intensity: 0.7), trigger: model.intervalCountdown)
        .sheet(isPresented: $showSummary) {
            if let run = model.record {
                NavigationStack {
                    RunSummaryView(run: run)
                        .toolbar {
                            ToolbarItem(placement: .confirmationAction) { Button("Done") { showSummary = false } }
                        }
                }
                .preferredColorScheme(.dark)
            }
        }
        .sheet(isPresented: $showSettings) {
            SettingsView { showShortcutSetup = true }
        }
        .sheet(isPresented: $showShortcutSetup) {
            if let file = CorosAppLauncher.bundledShortcut {
                ShortcutShareSheet(file: file) { completed in
                    if completed { shortcutAdded = true }
                    showShortcutSetup = false
                }
            }
        }
        .confirmationDialog("End this run on the phone?", isPresented: $confirmEnd, titleVisibility: .visible) {
            Button("End and save run", role: .destructive) { model.endRun() }
        } message: {
            Text("Use this if the watch finished but TreadPod didn't notice.")
        }
        .sensoryFeedback(.impact(weight: .heavy), trigger: model.laps.count)
        .task { await model.run() }
        .onChange(of: usePiPod, initial: true) { model.setPodEnabled(usePiPod) }
        #if DEBUG
        // Launch with `-demoChooseWorkout` to open the workout sheet (fill the library with `-demoLibrary`).
        .onAppear { if ProcessInfo.processInfo.arguments.contains("-demoChooseWorkout") { showIntervals = true } }
        #endif
        .onChange(of: model.needsCorosOpen) { openCorosIfNeeded() }
        .onChange(of: scenePhase, initial: true) {
            // Keep the screen on whenever TreadPod is in front, including after coming back from COROS.
            UIApplication.shared.isIdleTimerDisabled = scenePhase == .active
            openCorosIfNeeded()
        }
    }

    // MARK: Opening COROS

    /// Opens COROS by itself when a run is recording without heart rate, so the stream starts without a tap.
    private func openCorosIfNeeded() {
        guard scenePhase == .active, shortcutAdded || CorosAppLauncher.directURL != nil, model.needsCorosOpen else {
            return
        }
        model.corosOpened(automatic: true)
        CorosAppLauncher.open(shortcutAdded: shortcutAdded)
    }

    private func openCorosByHand() {
        if canOpenCoros {
            model.corosOpened(automatic: false)
            CorosAppLauncher.open(shortcutAdded: shortcutAdded)
        } else {
            showShortcutSetup = true
        }
    }

    // MARK: Top bar

    private var topBar: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 10) {
                StatusPill(state: model.linkState, phase: model.phase)
                if usePiPod { PodPill(state: model.podState) }
                if isActive { totals }
                Spacer(minLength: 0)
                menu
            }
            if let error = model.saveError {
                Text(error).font(.footnote).foregroundStyle(Theme.danger)
            }
        }
    }

    private var totals: some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text(Format.duration(model.movingSeconds))
            Text("·").foregroundStyle(Theme.secondary)
            Text(Format.miles(model.distanceMeters))
            + Text(" MI").font(Theme.number(15, weight: .semibold)).foregroundStyle(Theme.secondary)
            if model.clockMatchesWatch || model.watchDistanceMeters != nil {
                HStack(spacing: 3) {
                    Image(systemName: "applewatch")
                        .font(.system(size: 13, weight: .semibold))
                    if let watchMeters = model.watchDistanceMeters {
                        Text(Format.miles(watchMeters)).font(Theme.number(16, weight: .semibold))
                    }
                }
                .foregroundStyle(Theme.secondary)
                .accessibilityElement(children: .combine)
                .accessibilityLabel(model.watchDistanceMeters.map { "Watch distance \(Format.miles($0)) miles" }
                                    ?? "Time matches the watch")
            }
        }
        .font(Theme.number(isLandscape ? 22 : 24, weight: .semibold))
        .lineLimit(1)
        .minimumScaleFactor(0.7)
    }

    private var menu: some View {
        Menu {
            Button("End run", systemImage: "stop.circle", role: .destructive) { confirmEnd = true }
                .disabled(!isActive)
            if model.intervals != nil {
                Button("End workout", systemImage: "xmark.circle") { model.endIntervals() }
            } else {
                Button(isActive ? "Start workout" : "Choose workout", systemImage: "timer") { showIntervals = true }
            }
            Button("Run history", systemImage: "list.bullet.rectangle") { showHistory = true }
            Button("Settings", systemImage: "slider.horizontal.3") { showSettings = true }
            Button("Inspect watch", systemImage: "antenna.radiowaves.left.and.right") { showInspector = true }
        } label: {
            Image(systemName: "ellipsis")
                .font(.system(size: 18, weight: .bold))
                .frame(width: 44, height: 44)
                .background(Theme.raised, in: Circle())
        }
        .accessibilityLabel("Menu")
    }

    // MARK: Before the run: finding the watch

    private var findingWatch: some View {
        VStack(alignment: .leading, spacing: 18) {
            topBar
            VStack(alignment: .leading, spacing: 10) {
                Text(findingTitle)
                    .font(.system(size: 44, weight: .bold).width(.compressed))
                Text(findingMessage)
                    .font(.body)
                    .foregroundStyle(Theme.secondary)
            }
            .padding(.horizontal, 4)
            Checklist {
                CheckRow(status: bluetoothStatus, title: bluetoothTitle, detail: bluetoothDetail)
                CheckRow(status: .waiting, title: "Watch connected to the COROS app",
                         detail: "Open COROS and check the watch shows Connected")
                CheckRow(status: .waiting, title: "Watch awake and nearby", detail: "Press any button on the watch", last: true)
            }
            Spacer(minLength: 12)
            WideButton(title: "Open COROS", systemImage: "arrow.up.forward.app.fill") { openCorosByHand() }
            Button("Still stuck? Inspect watch") { showInspector = true }
                .font(.subheadline.weight(.semibold))
                .frame(maxWidth: .infinity, minHeight: 44)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
    }

    private var findingTitle: String {
        switch model.linkState {
        case .attaching: "Connecting to your watch"
        case .failed: "Watch problem"
        default: "Looking for your watch"
        }
    }

    private var findingMessage: String {
        if case .failed(let message) = model.linkState { return "\(message). TreadPod will keep trying." }
        return "TreadPod uses the connection your phone already has with the watch, so there's no pairing. It keeps looking while you check these."
    }

    private var bluetoothStatus: CheckStatus {
        switch model.linkState {
        case .bluetoothOff, .unauthorized: .problem
        case .starting: .waiting
        default: .done
        }
    }

    private var bluetoothTitle: String {
        switch model.linkState {
        case .bluetoothOff: "Turn on Bluetooth"
        case .unauthorized: "Allow Bluetooth for TreadPod"
        default: "Bluetooth is on"
        }
    }

    private var bluetoothDetail: String? {
        model.linkState == .unauthorized ? "Settings > TreadPod > Bluetooth" : nil
    }

    // MARK: Before the run: ready, and after a run

    /// The workout picked before the run, or a button to pick one.
    @ViewBuilder
    private var queuedWorkoutRow: some View {
        if let workout = model.queuedWorkout {
            HStack(spacing: 12) {
                Image(systemName: "timer").foregroundStyle(Theme.paused)
                VStack(alignment: .leading, spacing: 2) {
                    Text(workout.name ?? "\(workout.reps) × intervals").font(.headline)
                    Text("Starts with the run").font(.footnote).foregroundStyle(Theme.secondary)
                }
                Spacer(minLength: 0)
                Button { model.clearQueuedWorkout() } label: {
                    Image(systemName: "xmark").font(.subheadline.weight(.bold)).frame(width: 44, height: 44)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Remove workout")
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 6)
            .background(Theme.panel, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        } else if model.phase != .finished {
            WideButton(title: "Choose a workout", systemImage: "timer", style: .subtle) { showIntervals = true }
        }
    }

    private var readyScreen: some View {
        VStack(alignment: .leading, spacing: 16) {
            topBar
            if model.phase == .finished { finishedSummary } else { readyChecklist }
            Spacer(minLength: 12)
            queuedWorkoutRow
            startingSpeedPanel
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
    }

    private var readyChecklist: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("Ready when\nyou are")
                .font(.system(size: 52, weight: .bold).width(.compressed))
                .padding(.horizontal, 4)
            Checklist {
                CheckRow(status: .done, title: "Watch connected", detail: watchName)
                CheckRow(status: .next, title: "Start Indoor Run on the watch",
                         detail: "TreadPod starts with it, at the watch's time")
                if canOpenCoros {
                    CheckRow(status: .upcoming, title: "Heart rate",
                             detail: "COROS opens by itself when the run starts, then comes back here", last: true)
                } else {
                    CheckRow(status: .problem, title: "Heart rate needs a one-time setup",
                             detail: "Add the Open COROS shortcut so TreadPod can start heart rate for you", last: true) {
                        Button("Set up") { showShortcutSetup = true }
                            .font(.subheadline.weight(.bold))
                            .padding(.horizontal, 14)
                            .frame(minHeight: 36)
                            .background(Theme.raised, in: Capsule())
                    }
                }
            }
        }
    }

    private var watchName: String? {
        if case .attached(let name) = model.linkState { name } else { nil }
    }

    private var finishedSummary: some View {
        VStack(alignment: .leading, spacing: 12) {
            FieldLabel("Run saved")
            Text(Format.duration(model.movingSeconds))
                .font(Theme.number(96))
                .lineLimit(1)
                .minimumScaleFactor(0.5)
            HStack(alignment: .top) {
                Figure(label: "Miles", value: Format.miles(model.distanceMeters))
                Figure(label: "Avg HR", value: model.record?.averageHeartRate.map(String.init) ?? "--")
                Figure(label: "Laps", value: "\(model.record?.lapCount ?? 1)")
            }
            Button { showSummary = true } label: {
                Label("View summary", systemImage: "chart.xyaxis.line")
                    .font(.headline)
                    .padding(.horizontal, 16)
                    .frame(minHeight: 44)
                    .background(Theme.raised, in: Capsule())
            }
            .buttonStyle(.plain)
            Text("Start another run on the watch to go again.")
                .font(.footnote)
                .foregroundStyle(Theme.secondary)
        }
        .padding(.horizontal, 4)
    }

    private var startingSpeedPanel: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .firstTextBaseline) {
                FieldLabel("Starting speed")
                Spacer()
                Text(Speed.text(model.mph)).font(Theme.number(34))
                    + Text(model.secondsPerMile.map { "  MPH · \(Format.pace($0))" } ?? "  MPH")
                    .font(Theme.label).foregroundColor(Theme.secondary)
            }
            .padding(.horizontal, 4)
            presetGrid
            Text("Set this to the belt speed you'll start at, so the first lap's distance is right.")
                .font(.footnote)
                .foregroundStyle(Theme.secondary)
                .padding(.horizontal, 4)
        }
        .padding(14)
        .background(Theme.panel, in: RoundedRectangle(cornerRadius: 28, style: .continuous))
    }

    // MARK: During the run

    @ViewBuilder
    private var dashboard: some View {
        if isLandscape {
            HStack(alignment: .top, spacing: 14) {
                VStack(spacing: 8) {
                    topBar
                    heartTile
                    lapTiles
                    lapArea
                    Spacer(minLength: 0)
                }
                .frame(maxWidth: .infinity)
                controls.frame(maxWidth: .infinity)
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 10)
        } else {
            VStack(spacing: 10) {
                topBar
                heartTile
                lapTiles
                lapArea
                Spacer(minLength: 0)
                controls
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
        }
    }

    /// COROS stops heart rate about two minutes after it goes to the background unless it's force-quit.
    private var closeCorosBanner: some View {
        HStack(spacing: 12) {
            Image(systemName: "rectangle.stack").font(.title3).foregroundStyle(Theme.paused)
            Text("Heart rate is on. Swipe COROS away in the app switcher so it keeps going all run.")
                .font(.callout)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
            Button("Done") { model.dismissCloseCorosHint() }
                .font(.subheadline.weight(.bold))
                .padding(.horizontal, 14)
                .frame(minHeight: 44)
                .background(Theme.raised, in: Capsule())
                .buttonStyle(.plain)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background(Theme.panel, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
    }

    /// Lap average is the big number; current heart rate sits beside it in the zone color.
    /// Keeps the same size when heart rate is missing, so nothing else on the screen moves.
    private var heartTile: some View {
        let lapAverage = model.currentLap.averageHeartRate
        return VStack(alignment: .leading, spacing: 6) {
            if let bpm = model.heartRate {
                HStack {
                    FieldLabel("Lap \(model.currentLap.number) avg HR")
                    Spacer()
                    FieldLabel(model.phase == .paused ? "Paused" : "Now")
                }
                HStack(alignment: .lastTextBaseline) {
                    Text(lapAverage.map(String.init) ?? "--")
                        .font(Theme.number(isLandscape ? 88 : 112))
                        .contentTransition(.numericText())
                        .lineLimit(1)
                        .minimumScaleFactor(0.5)
                    Spacer(minLength: 8)
                    VStack(alignment: .trailing, spacing: 2) {
                        HStack(spacing: 2) {
                            if let symbol = trendSymbol {
                                Image(systemName: symbol).font(.system(size: isLandscape ? 18 : 22, weight: .heavy))
                            }
                            Text("\(bpm)")
                                .font(Theme.number(isLandscape ? 52 : 64))
                                .contentTransition(.numericText())
                        }
                        Text(zoneCaption)
                            .font(Theme.label).tracking(1)
                    }
                    .foregroundStyle(zoneColor)
                }
                Spacer(minLength: 0)
                ZoneBar(zone: zone)
            } else {
                HStack {
                    FieldLabel("Heart rate")
                    Spacer()
                    Text("CONNECTING").font(Theme.label).tracking(1).foregroundStyle(Theme.paused)
                }
                Text(connectingMessage)
                    .font(.callout)
                    .foregroundStyle(.white.opacity(0.85))
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
                Button(action: openCorosByHand) {
                    Label(canOpenCoros ? "Open COROS again" : "Set up Open COROS",
                          systemImage: canOpenCoros ? "arrow.up.forward.app.fill" : "square.and.arrow.down")
                        .font(.subheadline.weight(.bold))
                        .padding(.horizontal, 16)
                        .frame(minHeight: 44)
                        .background(Theme.raised, in: Capsule())
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .frame(height: isLandscape ? 160 : 180)
        .background(Theme.panel, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
    }

    private var trendSymbol: String? {
        switch model.heartRateTrend {
        case .rising: "arrow.up"
        case .falling: "arrow.down"
        case .steady, nil: nil
        }
    }

    private var zoneCaption: String {
        guard let zone else { return "" }
        let time = model.secondsInCurrentZone(zones).map { " · \(Format.duration($0))" } ?? ""
        return "ZONE \(zone)\(time)"
    }

    private var connectingMessage: String {
        guard canOpenCoros else {
            return "Heart rate starts when COROS opens during the run. Add the Open COROS shortcut once to do that for you."
        }
        guard let seconds = model.secondsSinceCorosOpen else {
            return "Opening COROS to start heart rate."
        }
        return "COROS opened \(Format.duration(seconds)) ago. Heart rate usually shows a few seconds after coming back."
    }

    @ViewBuilder
    private var lapTiles: some View {
        if let intervals = model.intervals {
            intervalTiles(intervals)
        } else {
            HStack(spacing: 10) {
                LapFigure(label: model.phase == .paused ? "Lap \(model.currentLap.number) · paused" : "Lap \(model.currentLap.number)",
                          value: Format.duration(model.currentLap.movingSeconds), compact: isLandscape)
                    .opacity(model.phase == .paused ? 0.6 : 1)
                LapFigure(label: "Lap pace", value: model.currentLap.secondsPerMile.map(Format.pace) ?? "--",
                          compact: isLandscape)
            }
            .fixedSize(horizontal: false, vertical: true)
        }
    }

    /// While a workout runs: what's left of this step, and what comes next at the speed it will actually use.
    private func intervalTiles(_ intervals: IntervalProgress) -> some View {
        let paused = model.phase == .paused ? " · paused" : ""
        let next: String
        if let step = intervals.next {
            let speed = intervals.speed(for: step).map { " · \(Speed.text($0))" } ?? ""
            next = "\(Workout.name(of: step, reps: intervals.plan.reps, short: true)) \(Workout.length(of: step))\(speed)"
        } else {
            next = intervals.finishSpeed.map { "Cool-down · \(Speed.text($0))" } ?? "Done"
        }
        let remaining: String = switch model.intervalRemaining {
        case .seconds(let value): Format.duration(value)
        case .meters(let value): "\(Format.miles(value)) mi"
        case .open, nil: "LAP"
        }
        return HStack(spacing: 10) {
            LapFigure(label: Workout.name(of: intervals.segment, reps: intervals.plan.reps) + paused, value: remaining,
                      compact: isLandscape)
                .opacity(model.phase == .paused ? 0.6 : 1)
            VStack(alignment: .leading, spacing: 2) {
                FieldLabel("Next")
                Text(next)
                    .font(Theme.number(isLandscape ? 22 : 26, weight: .semibold))
                    .lineLimit(2)
                    .minimumScaleFactor(0.6)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, isLandscape ? 6 : 10)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .background(Theme.panel, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
        }
        .fixedSize(horizontal: false, vertical: true)
    }

    /// The swipe-away hint, or the lap table once there's a finished lap. The hint takes the table's place so the
    /// controls never get pushed off screen.
    @ViewBuilder
    private var lapArea: some View {
        if model.showCloseCorosHint {
            closeCorosBanner
        } else if model.laps.count > 1 {
            lapTable
        }
    }

    /// Finished laps, newest first, for comparing intervals at a glance. Shown from the first finished lap at a
    /// fixed height, scrolling past the visible rows. Heart rate is colored by zone.
    private var lapTable: some View {
        let finished = Array(model.laps.dropLast().reversed())
        let rowHeight: CGFloat = 26
        // Hiding incline frees a row's worth of space for one more lap.
        let visibleRows: CGFloat = isLandscape || showIncline ? 2 : 3
        return VStack(spacing: 2) {
            LapTableRow(cells: ["LAP", "TIME", "MI", "PACE", "AVG ♥"], header: true)
            ScrollView {
                LazyVStack(spacing: 0) {
                    ForEach(finished, id: \.number) { lap in
                        LapTableRow(cells: [
                            "\(lap.number)",
                            Format.duration(lap.movingSeconds),
                            Format.miles(lap.distanceMeters),
                            lap.secondsPerMile.map(Format.pace) ?? "--",
                            lap.averageHeartRate.map(String.init) ?? "--",
                        ], newest: lap.number == finished.first?.number,
                           lastColor: lap.averageHeartRate.map { Theme.accent(forZone: zones.zone(for: $0)) })
                        .frame(height: rowHeight)
                    }
                }
            }
            .scrollIndicators(.visible)
        }
        .frame(height: 16 + rowHeight * visibleRows)
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .background(Theme.panel, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
    }

    // MARK: Controls

    private var controls: some View {
        VStack(spacing: isLandscape ? 8 : 10) {
            // Speed
            HStack(spacing: 10) {
                RoundButton(symbol: "minus", size: isLandscape ? 52 : 64, label: "Slower by 0.1") { model.adjustSpeed(by: -0.1) }
                VStack(spacing: 0) {
                    Text(Speed.text(model.mph))
                        .font(Theme.number(isLandscape ? 46 : 54))
                        .contentTransition(.numericText(value: model.mph))
                    FieldLabel(model.secondsPerMile.map { "mph · \(Format.pace($0)) /mi" } ?? "mph · stopped")
                }
                .frame(maxWidth: .infinity)
                RoundButton(symbol: "plus", size: isLandscape ? 52 : 64, label: "Faster by 0.1") { model.adjustSpeed(by: 0.1) }
            }
            presetGrid

            if showIncline { inclineRow }

            // Rest and lap
            HStack(spacing: 10) {
                Button { model.toggleRest(restSpeed: restSpeed) } label: {
                    VStack(spacing: 2) {
                        Text(model.isResting ? "RESUME" : "REST")
                            .font(.system(size: 19, weight: .heavy).width(.expanded))
                        Text("to \(Speed.text(model.speedBeforeRest ?? restSpeed)) mph")
                            .font(Theme.number(18, weight: .semibold))
                            .foregroundStyle(model.isResting ? .black.opacity(0.6) : Theme.secondary)
                    }
                    .foregroundStyle(model.isResting ? .black : .white)
                    .frame(maxWidth: .infinity, minHeight: isLandscape ? 60 : 76)
                    .background(model.isResting ? Color.white : Theme.raised,
                                in: RoundedRectangle(cornerRadius: 22, style: .continuous))
                }
                .buttonStyle(PressScale(feel: .heavy))
                .frame(maxWidth: 120)

                Button { model.lap() } label: {
                    Text("LAP")
                        .font(.system(size: 30, weight: .heavy).width(.expanded))
                        .tracking(4)
                        .foregroundStyle(.black)
                        .frame(maxWidth: .infinity, minHeight: isLandscape ? 60 : 76)
                        .background(.white, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
                }
                .buttonStyle(PressScale(feel: nil))
            }
        }
        .padding(12)
        .background(Theme.panel, in: RoundedRectangle(cornerRadius: 28, style: .continuous))
    }

    private var inclineRow: some View {
        HStack(spacing: 10) {
            FieldLabel("Incline")
            Spacer()
            RoundButton(symbol: "minus", size: 44, label: "Incline down") { model.adjustIncline(by: -RunModel.inclineStep) }
            Text("\(model.incline.formatted(.number.precision(.fractionLength(1))))%")
                .font(Theme.number(30))
                .frame(minWidth: 70)
            RoundButton(symbol: "plus", size: 44, label: "Incline up") { model.adjustIncline(by: RunModel.inclineStep) }
        }
        .padding(.horizontal, 4)
    }

    private var presetGrid: some View {
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: SpeedPresets.columns), spacing: 8) {
            ForEach(presets, id: \.self) { presetChip($0) }
        }
    }

    private func presetChip(_ value: Double) -> some View {
        let selected = !model.isResting && abs(model.mph - value) < 0.001
        return Button { model.setSpeed(value) } label: {
            Text(Speed.text(value))
                .font(Theme.number(isLandscape ? 26 : 30, weight: .semibold))
                .foregroundStyle(selected ? .black : .white)
                .frame(maxWidth: .infinity, minHeight: isLandscape ? 44 : 52)
                .background(selected ? Color.white : Theme.raised,
                            in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(PressScale())
    }
}

// MARK: - Pieces

private struct StatusPill: View {
    let state: WatchLinkState
    let phase: RunModel.Phase

    var body: some View {
        HStack(spacing: 6) {
            Circle().fill(dotColor).frame(width: 9, height: 9)
            Text(text).font(Theme.label).tracking(1).lineLimit(1)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .background(Theme.raised, in: Capsule())
    }

    private var text: String {
        switch state {
        case .starting: "STARTING"
        case .bluetoothOff: "BLUETOOTH OFF"
        case .unauthorized: "ALLOW BLUETOOTH"
        case .searching: "FINDING WATCH"
        case .attaching: "CONNECTING"
        case .failed: "WATCH ERROR"
        case .attached(let name):
            switch phase {
            case .waiting: Self.shortName(name)
            case .recording: "REC"
            case .paused: "PAUSED"
            case .finished: "SAVED"
            }
        }
    }

    /// "COROS APEX Pro" becomes "APEX PRO".
    private static func shortName(_ name: String) -> String {
        let upper = name.uppercased()
        return upper.hasPrefix("COROS ") ? String(upper.dropFirst(6)) : upper
    }

    private var dotColor: Color {
        switch state {
        case .attached:
            switch phase {
            case .recording: Theme.danger
            case .paused: Theme.paused
            case .waiting: Theme.accent(forZone: 2)
            case .finished: Theme.secondary
            }
        case .starting, .searching, .attaching: Theme.paused
        case .bluetoothOff, .unauthorized, .failed: Theme.danger
        }
    }
}

/// Shows whether the Pi footpod is connected and the watch is reading it.
private struct PodPill: View {
    let state: PodLinkState

    var body: some View {
        HStack(spacing: 6) {
            Circle().fill(dotColor).frame(width: 9, height: 9)
            Text(text).font(Theme.label).tracking(1).lineLimit(1)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .background(Theme.raised, in: Capsule())
    }

    private var text: String {
        switch state {
        case .off: "POD OFF"
        case .bluetoothOff, .unauthorized, .failed: "POD ERROR"
        case .searching: "FINDING POD"
        case .connecting: "POD CONNECTING"
        case .connected(watch: false, _): "POD · NO WATCH"
        case .connected(watch: true, incline: true): "POD · INCLINE"
        case .connected(watch: true, incline: false): "POD"
        }
    }

    private var dotColor: Color {
        switch state {
        case .connected(watch: true, _): Theme.accent(forZone: 2)
        case .connected(watch: false, _), .searching, .connecting: Theme.paused
        case .off: Theme.secondary
        case .bluetoothOff, .unauthorized, .failed: Theme.danger
        }
    }
}

/// A rounded panel of setup steps.
private struct Checklist<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        VStack(spacing: 0) { content }
            .padding(.horizontal, 16)
            .padding(.vertical, 4)
            .background(Theme.panel, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
    }
}

private enum CheckStatus { case done, next, upcoming, waiting, problem }

/// One setup step: a status mark, a title, an optional hint and an optional button.
private struct CheckRow<Accessory: View>: View {
    let status: CheckStatus
    let title: String
    var detail: String?
    var last = false
    @ViewBuilder var accessory: Accessory

    var body: some View {
        HStack(spacing: 14) {
            mark.frame(width: 28, height: 28)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.body.weight(.semibold))
                    .foregroundStyle(status == .upcoming ? .white.opacity(0.75) : .white)
                if let detail {
                    Text(detail).font(.subheadline).foregroundStyle(Theme.secondary)
                }
            }
            Spacer(minLength: 0)
            accessory
        }
        .padding(.vertical, 14)
        .overlay(alignment: .bottom) {
            if !last { Rectangle().fill(Theme.raised).frame(height: 1) }
        }
    }

    @ViewBuilder
    private var mark: some View {
        switch status {
        case .done:
            Image(systemName: "checkmark")
                .font(.system(size: 14, weight: .heavy))
                .foregroundStyle(.black)
                .frame(width: 28, height: 28)
                .background(Theme.accent(forZone: 2), in: Circle())
        case .next:
            Circle().strokeBorder(.white, lineWidth: 2)
                .overlay(Circle().fill(.white).frame(width: 10, height: 10))
        case .upcoming:
            Circle().strokeBorder(Color(white: 0.36), lineWidth: 2)
        case .waiting:
            Circle().strokeBorder(Theme.paused, lineWidth: 2)
        case .problem:
            Image(systemName: "exclamationmark")
                .font(.system(size: 14, weight: .heavy))
                .foregroundStyle(.black)
                .frame(width: 28, height: 28)
                .background(Theme.paused, in: Circle())
        }
    }
}

extension CheckRow where Accessory == EmptyView {
    init(status: CheckStatus, title: String, detail: String? = nil, last: Bool = false) {
        self.init(status: status, title: title, detail: detail, last: last) { EmptyView() }
    }
}

private struct WideButton: View {
    enum Style { case primary, subtle }
    let title: String
    let systemImage: String
    var style: Style = .primary
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Label(title, systemImage: systemImage)
                .font(.headline)
                .foregroundStyle(style == .primary ? Color.black : Color.white)
                .frame(maxWidth: .infinity, minHeight: style == .primary ? 60 : 50)
                .background(style == .primary ? Color.white : Theme.raised,
                            in: RoundedRectangle(cornerRadius: 20, style: .continuous))
        }
        .buttonStyle(PressScale())
    }
}

private struct LapFigure: View {
    let label: String
    let value: String
    let compact: Bool

    var body: some View {
        Group {
            if compact {
                HStack(alignment: .firstTextBaseline) {
                    FieldLabel(label)
                    Spacer(minLength: 4)
                    Text(value).font(Theme.number(44))
                }
            } else {
                VStack(alignment: .leading, spacing: 0) {
                    FieldLabel(label)
                    Text(value).font(Theme.number(60))
                }
            }
        }
        .lineLimit(1)
        .minimumScaleFactor(0.6)
        .padding(.horizontal, 14)
        .padding(.vertical, compact ? 6 : 10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Theme.panel, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
    }
}

/// Five zone segments in their colors; the current zone is bright and taller.
private struct ZoneBar: View {
    let zone: Int?

    var body: some View {
        HStack(spacing: 4) {
            ForEach(1...5, id: \.self) { index in
                Capsule()
                    .fill(Theme.accent(forZone: index).opacity(index == zone ? 1 : 0.3))
                    .frame(height: index == zone ? 10 : 6)
            }
        }
        .frame(height: 10)
        .accessibilityLabel(zone.map { "Zone \($0)" } ?? "No zone")
    }
}

private struct Figure: View {
    let label: String
    let value: String

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            FieldLabel(label)
            Text(value).font(Theme.number(34, weight: .semibold))
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private struct RoundButton: View {
    let symbol: String
    var size: CGFloat = 60
    let label: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: size * 0.38, weight: .bold))
                .frame(width: size, height: size)
                .background(Theme.raised, in: Circle())
        }
        .buttonStyle(PressScale())
        .accessibilityLabel(label)
    }
}

/// Feels like a physical key: a crisp tap the moment a finger lands, a softer one on release, a visible press-in
/// and a small spring back. Hard to miss mid-stride, where a haptic after lifting the finger is easy to miss.
private struct PressScale: ButtonStyle {
    enum Feel { case crisp, heavy }
    /// Nil for buttons whose result already gives its own haptic (LAP, so an ignored double tap stays silent).
    var feel: Feel? = .crisp

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.92 : 1)
            .brightness(configuration.isPressed ? -0.12 : 0)
            .animation(configuration.isPressed ? .easeOut(duration: 0.06) : .spring(response: 0.25, dampingFraction: 0.5),
                       value: configuration.isPressed)
            .sensoryFeedback(trigger: configuration.isPressed) { _, pressed in
                guard let feel else { return nil }
                if pressed {
                    return feel == .heavy ? .impact(weight: .heavy, intensity: 1) : .impact(flexibility: .rigid, intensity: 1)
                }
                return .impact(flexibility: .soft, intensity: 0.45)
            }
    }
}

/// One row of the lap table: lap, time, miles, pace, average heart rate.
private struct LapTableRow: View {
    let cells: [String]
    var header = false
    var newest = false
    /// Color for the last cell (average heart rate, by zone).
    var lastColor: Color?

    var body: some View {
        HStack(spacing: 0) {
            ForEach(Array(cells.enumerated()), id: \.offset) { index, cell in
                Text(cell)
                    .foregroundStyle(index == cells.count - 1 && !header ? lastColor ?? .primary : .primary)
                    .frame(maxWidth: .infinity, alignment: index == 0 ? .leading : .trailing)
            }
        }
        .font(header ? Theme.label : Theme.number(20, weight: newest ? .bold : .semibold))
        .tracking(header ? 1 : 0)
        .foregroundStyle(header ? Theme.secondary : .white.opacity(newest ? 1 : 0.7))
        .lineLimit(1)
        .minimumScaleFactor(0.7)
        .frame(height: header ? 14 : nil)
    }
}

/// How workout steps read on screen and in the setup sheet.
enum Workout {
    static func name(of step: IntervalPlan.Segment, reps: Int, short: Bool = false) -> String {
        switch step.kind {
        case .warmUp: "Warm-up"
        case .coolDown: "Cool-down"
        case .rest: "Rest"
        case .work: short || reps < 2 ? "Rep \(step.rep)" : "Rep \(step.rep) of \(reps)"
        }
    }

    static func length(of step: IntervalPlan.Segment) -> String {
        switch step.length {
        case .seconds(let value): Format.duration(value)
        case .meters(let value): "\(Format.miles(value)) mi"
        case .open: "to LAP"
        }
    }
}

enum Format {
    static func pace(_ secondsPerMile: Double) -> String {
        let total = Int(secondsPerMile.rounded())
        return String(format: "%d:%02d", total / 60, total % 60)
    }

    static func duration(_ seconds: Double) -> String {
        let total = Int(max(seconds, 0))
        let hours = total / 3600, minutes = (total % 3600) / 60, secs = total % 60
        return hours > 0 ? String(format: "%d:%02d:%02d", hours, minutes, secs) : String(format: "%d:%02d", minutes, secs)
    }

    static func miles(_ meters: Double) -> String {
        (meters / RunModel.metersPerMile).formatted(.number.precision(.fractionLength(2)))
    }
}

#Preview {
    let store = InMemoryRunStore()
    RunView(model: RunModel(watch: MockWatchLink(), store: store), store: store)
}
