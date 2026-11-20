@preconcurrency import CoreBluetooth
import Foundation
import os

private let log = Logger(subsystem: Bundle.main.bundleIdentifier ?? "treadpod", category: "pi-pod")

/// Connects to the Raspberry Pi footpod and writes the tapped speed to its control service.
@MainActor
final class CoreBluetoothPodLink: NSObject, PodLink {
    let states: AsyncStream<PodLinkState>
    private let continuation: AsyncStream<PodLinkState>.Continuation
    private var central: CBCentralManager?
    private var pod: CBPeripheral?
    private var command: CBCharacteristic?
    /// Footpods that turned out not to be TreadPod's Pi, so scanning skips them.
    private var ignored: Set<UUID> = []
    private var running = false
    private var metersPerSecond = 0.0
    private var inclinePercent = 0.0
    private var lastState: PodLinkState = .off

    override init() {
        (states, continuation) = AsyncStream.makeStream(bufferingPolicy: .bufferingNewest(8))
        super.init()
    }

    func start() {
        guard !running else { return }
        running = true
        if let central {
            if central.state == .poweredOn { scan() }
        } else {
            setState(.searching)
            central = CBCentralManager(delegate: self, queue: .main)
        }
    }

    func stop() {
        running = false
        central?.stopScan()
        if let pod { central?.cancelPeripheralConnection(pod) }
        pod = nil
        command = nil
        setState(.off)
    }

    func setSpeed(mph: Double) {
        metersPerSecond = mph * RSCMeasurement.metersPerSecondPerMph
        sendSpeed()
    }

    func setIncline(percent: Double) {
        inclinePercent = percent
        sendIncline()
    }

    private func sendSpeed() {
        guard let pod, let command else { return }
        pod.writeValue(PodProtocol.setSpeed(metersPerSecond: metersPerSecond), for: command, type: .withResponse)
    }

    private func sendIncline() {
        guard let pod, let command else { return }
        pod.writeValue(PodProtocol.setIncline(percent: inclinePercent), for: command, type: .withResponse)
    }

    private func setState(_ state: PodLinkState) {
        guard state != lastState else { return }
        lastState = state
        continuation.yield(state)
    }

    private func scan() {
        guard running, let central, central.state == .poweredOn, pod == nil else { return }
        setState(.searching)
        // The Pi advertises the footpod service; on a Mac the control service may be the one that fits.
        central.scanForPeripherals(withServices: [PodProtocol.rscService, PodProtocol.controlService])
    }

    /// Drops a peripheral that isn't the Pi and keeps looking.
    private func reject(_ peripheral: CBPeripheral, reason: String) {
        log.info("Skipping \(peripheral.name ?? "device", privacy: .public): \(reason, privacy: .public)")
        ignored.insert(peripheral.identifier)
        central?.cancelPeripheralConnection(peripheral)
        pod = nil
        command = nil
        scan()
    }
}

extension CoreBluetoothPodLink: @preconcurrency CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        switch central.state {
        case .poweredOn:
            scan()
        case .poweredOff:
            pod = nil
            command = nil
            setState(running ? .bluetoothOff : .off)
        case .unauthorized:
            setState(.unauthorized)
        default:
            break
        }
    }

    func centralManager(
        _ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
        advertisementData: [String: Any], rssi RSSI: NSNumber
    ) {
        guard running, pod == nil, !ignored.contains(peripheral.identifier) else { return }
        log.info("Found \(peripheral.name ?? "footpod", privacy: .public)")
        central.stopScan()
        pod = peripheral
        peripheral.delegate = self
        setState(.connecting)
        central.connect(peripheral)
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        peripheral.discoverServices([PodProtocol.controlService])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        guard peripheral == pod else { return }
        log.error("Connect failed: \(error?.localizedDescription ?? "unknown", privacy: .public)")
        pod = nil
        scan()
    }

    func centralManager(
        _ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?
    ) {
        guard peripheral == pod, running else { return }
        log.info("Pi disconnected: \(error?.localizedDescription ?? "no error", privacy: .public)")
        command = nil
        setState(.connecting)
        // A pending connect never times out, so this reconnects whenever the Pi comes back.
        central.connect(peripheral)
    }
}

extension CoreBluetoothPodLink: @preconcurrency CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard let service = peripheral.services?.first(where: { $0.uuid == PodProtocol.controlService }) else {
            reject(peripheral, reason: "no TreadPod control service")
            return
        }
        peripheral.discoverCharacteristics([PodProtocol.command, PodProtocol.state], for: service)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        let characteristics = service.characteristics ?? []
        guard let command = characteristics.first(where: { $0.uuid == PodProtocol.command }),
              let state = characteristics.first(where: { $0.uuid == PodProtocol.state })
        else {
            setState(.failed("The Pi's control service is incomplete"))
            return
        }
        self.command = command
        peripheral.setNotifyValue(true, for: state)
        setState(.connected(watch: false))
        sendSpeed()
        sendIncline()
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard characteristic.uuid == PodProtocol.state, let value = characteristic.value,
              let state = PodProtocol.decodeState(value)
        else { return }
        setState(.connected(watch: state.watchSubscribed, incline: state.treadmillSubscribed))
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        if let error { log.error("Write failed: \(error.localizedDescription, privacy: .public)") }
    }
}
