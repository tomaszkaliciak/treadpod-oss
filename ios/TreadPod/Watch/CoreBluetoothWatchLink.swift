@preconcurrency import CoreBluetooth
import Foundation
import os

private let log = Logger(subsystem: Bundle.main.bundleIdentifier ?? "treadpod", category: "watch")

/// Attaches to the COROS watch over the connection iOS already has with it and listens to the
/// COROS command channel. Never writes to the watch.
@MainActor
final class CoreBluetoothWatchLink: NSObject, WatchLink {
    private static let deviceInfoService = CBUUID(string: "180A")
    private static let commandService = CBUUID(string: "6E400001-B5A3-F393-E0A9-77656C6F6F70")
    private static let notifyCharacteristic = CBUUID(string: "6E400003-B5A3-F393-E0A9-77656C6F6F70")
    private static let searchInterval: Duration = .seconds(3)

    let events: AsyncStream<WatchEvent>
    private let continuation: AsyncStream<WatchEvent>.Continuation
    private var central: CBCentralManager?
    private var watch: CBPeripheral?
    private var assembler = CorosFrameAssembler()
    private var unrecognized = UnrecognizedMessageFilter()
    private var searchTask: Task<Void, Never>?
    private var running = false

    override init() {
        (events, continuation) = AsyncStream.makeStream(bufferingPolicy: .bufferingNewest(64))
        super.init()
        continuation.yield(.state(.starting))
    }

    func start() {
        running = true
        if let central {
            if central.state == .poweredOn { search() }
        } else {
            central = CBCentralManager(delegate: self, queue: .main)
        }
    }

    /// Releases TreadPod's use of the link. The system and COROS app keep their connection.
    func stop() {
        running = false
        searchTask?.cancel()
        if let watch { central?.cancelPeripheralConnection(watch) }
        watch = nil
    }

    private func setState(_ state: WatchLinkState) {
        continuation.yield(.state(state))
    }

    private func search() {
        guard running, let central, central.state == .poweredOn, watch == nil else { return }
        searchTask?.cancel()
        let candidates = central.retrieveConnectedPeripherals(withServices: [Self.deviceInfoService])
        guard let found = candidates.first(where: { $0.name?.uppercased().hasPrefix("COROS") == true }) else {
            setState(.searching)
            searchTask = Task { [weak self] in
                try? await Task.sleep(for: Self.searchInterval)
                guard !Task.isCancelled else { return }
                self?.search()
            }
            return
        }
        let name = found.name ?? "COROS watch"
        log.info("Attaching to \(name, privacy: .public)")
        watch = found
        assembler = CorosFrameAssembler()
        unrecognized = UnrecognizedMessageFilter()
        found.delegate = self
        setState(.attaching(name))
        central.connect(found)
    }

    private func detach(reason: String?) {
        watch = nil
        if let reason { log.info("Detached: \(reason, privacy: .public)") }
        search()
    }
}

extension CoreBluetoothWatchLink: @preconcurrency CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        switch central.state {
        case .poweredOn:
            search()
        case .poweredOff:
            watch = nil
            setState(.bluetoothOff)
        case .unauthorized:
            setState(.unauthorized)
        default:
            setState(.starting)
        }
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        peripheral.discoverServices([Self.commandService])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        setState(.failed("Couldn't attach: \(error?.localizedDescription ?? "unknown error")"))
        detach(reason: error?.localizedDescription)
    }

    func centralManager(
        _ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?
    ) {
        guard peripheral == watch else { return }
        detach(reason: error?.localizedDescription ?? "disconnected")
    }
}

extension CoreBluetoothWatchLink: @preconcurrency CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard let service = peripheral.services?.first(where: { $0.uuid == Self.commandService }) else {
            setState(.failed("This watch doesn't have the COROS data channel"))
            return
        }
        peripheral.discoverCharacteristics([Self.notifyCharacteristic], for: service)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard let channel = service.characteristics?.first(where: { $0.uuid == Self.notifyCharacteristic }) else {
            setState(.failed("COROS data channel not found"))
            return
        }
        peripheral.setNotifyValue(true, for: channel)
    }

    func peripheral(
        _ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?
    ) {
        if let error {
            setState(.failed("Watch refused: \(error.localizedDescription)"))
        } else if characteristic.isNotifying {
            setState(.attached(peripheral.name ?? "COROS watch"))
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard error == nil, let value = characteristic.value, let message = assembler.add(value) else { return }
        if unrecognized.shouldKeep(message) {
            continuation.yield(.unrecognized(WatchMessage(time: .now, command: message.command, payload: message.payload)))
        }
        if let update = CorosDecoder.decode(message) { continuation.yield(.update(update)) }
    }
}
