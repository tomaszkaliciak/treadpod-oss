@preconcurrency import CoreBluetooth
import Foundation
import Observation
import os

private let log = Logger(subsystem: Bundle.main.bundleIdentifier ?? "treadpod", category: "inspector")

/// Debug tool: finds the watch over its existing system connection and lists what it offers.
/// Reads readable values and listens to standard notify characteristics only. Never writes.
@MainActor
@Observable
final class WatchInspector: NSObject {
    struct Device: Identifiable {
        let id: UUID
        let name: String
    }

    struct Characteristic: Identifiable {
        let id: String
        let uuid: String
        let name: String
        let properties: String
        var value: String?
        var updates = 0
        var listening: String?
    }

    struct Service: Identifiable {
        let id: String
        let uuid: String
        let name: String
        var characteristics: [Characteristic] = []
    }

    enum Phase: Equatable {
        case idle
        case bluetoothUnavailable(String)
        case searched
        case connecting(String)
        case connected(String)
        case failed(String)
    }

    /// Services iOS is asked about when looking for already-connected devices.
    private static let probeServices = ["1800", "1801", "180A", "180F", "180D", "1805", "1814", "1816", "1818"]
        .map { CBUUID(string: $0) }
    /// Standard services whose notifications are safe to listen to.
    private static let listenServices: Set<String> = ["180D", "180F", "1814", "1816", "1818"]

    private(set) var phase: Phase = .idle
    private(set) var devices: [Device] = []
    private(set) var services: [Service] = []
    /// Every notification received, oldest first, capped at `messageLimit`.
    private(set) var messages: [String] = []
    private static let messageLimit = 400

    private var central: CBCentralManager?
    private var peripherals: [UUID: CBPeripheral] = [:]
    private var inspected: CBPeripheral?
    private var listenStart = Date()

    func start() {
        if let central {
            search(central)
        } else {
            central = CBCentralManager(delegate: self, queue: .main)
        }
    }

    func inspect(_ device: Device) {
        guard let central, let peripheral = peripherals[device.id] else { return }
        if let inspected { central.cancelPeripheralConnection(inspected) }
        services = []
        inspected = peripheral
        peripheral.delegate = self
        phase = .connecting(device.name)
        log.info("Connecting over existing link to \(device.name)")
        central.connect(peripheral)
    }

    /// Subscribes to every characteristic the watch can send on, including COROS's private channels.
    /// Read-only: TreadPod receives a copy of what the watch sends and never writes data to it.
    func listenToAll() {
        guard let inspected else { return }
        messages = []
        listenStart = Date()
        for service in inspected.services ?? [] {
            for characteristic in service.characteristics ?? [] {
                let canListen = characteristic.properties.contains(.notify) || characteristic.properties.contains(.indicate)
                if canListen, !characteristic.isNotifying {
                    inspected.setNotifyValue(true, for: characteristic)
                }
            }
        }
        log.info("Listening to all channels")
    }

    /// The COROS app's own start-live-data command, byte for byte (captured 2026-11-18).
    /// Framing: command `bd`, parts remaining `00`, body, then the sum of all bytes after the first.
    static let startLiveData = Data([0xBD, 0x00, 0x01, 0x03, 0x00, 0x00, 0x00, 0x00, 0x04])
    /// Query `0c`, which the COROS app sent right after `bd` and 0.24 s before the first live message.
    static let query0C = Data([0xA7, 0x00, 0x0C, 0x0C])
    private static let corosCommandChannel = CBUUID(string: "6E400002-B5A3-F393-E0A9-77656C6F6F70")

    /// Sends the start-live-data command once.
    func sendStartLiveData() {
        send(Self.startLiveData, label: "start live data")
    }

    /// Sends query `a7 00 0c 0c` once.
    func sendQuery0C() {
        send(Self.query0C, label: "query 0c")
    }

    /// Writes one captured COROS app command to the COROS command channel. These are the only writes the inspector makes.
    private func send(_ command: Data, label: String) {
        guard let inspected,
              let channel = inspected.services?
                  .flatMap({ $0.characteristics ?? [] })
                  .first(where: { $0.uuid == Self.corosCommandChannel })
        else {
            log.error("Send \(label): COROS command channel not found")
            messages.append("  SEND FAILED: COROS command channel not found. Tap Inspect first.")
            return
        }
        inspected.writeValue(command, for: channel, type: .withoutResponse)
        let seconds = String(format: "%7.2f", Date().timeIntervalSince(listenStart))
        let message = "\(seconds) SENT \(label): \(Self.describe(command))"
        messages.append(message)
        log.info("MSG \(message, privacy: .public)")
    }

    /// Releases TreadPod's use of the link. The system and COROS app keep their connection.
    func stop() {
        if let inspected { central?.cancelPeripheralConnection(inspected) }
        inspected = nil
    }

    var report: String {
        var lines = ["TreadPod watch inspector report", "Phase: \(phase)", "Devices found: \(devices.map(\.name).joined(separator: ", "))"]
        for service in services {
            lines.append("")
            lines.append("SERVICE \(service.uuid) (\(service.name))")
            for c in service.characteristics {
                var line = "  \(c.uuid) (\(c.name)) [\(c.properties)]"
                if let value = c.value { line += " = \(value)" }
                if let listening = c.listening { line += " listening: \(listening)" }
                if c.updates > 0 { line += " updates: \(c.updates)" }
                lines.append(line)
            }
        }
        if !messages.isEmpty {
            lines.append("")
            lines.append("MESSAGES (seconds since listen started, channel, bytes)")
            lines.append(contentsOf: messages)
        }
        return lines.joined(separator: "\n")
    }

    /// Prints the report to the Xcode console, for when the clipboard doesn't reach the Mac.
    func logReport() {
        log.info("REPORT BEGIN\n\(self.report, privacy: .public)\nREPORT END")
    }

    private func search(_ central: CBCentralManager) {
        let found = central.retrieveConnectedPeripherals(withServices: Self.probeServices)
        for peripheral in found { peripherals[peripheral.identifier] = peripheral }
        devices = found.map { Device(id: $0.identifier, name: $0.name ?? "Unnamed \($0.identifier.uuidString.prefix(8))") }
        log.info("Connected devices: \(self.devices.map(\.name))")
        phase = .searched
    }

    private func updateCharacteristic(_ characteristic: CBCharacteristic, countUpdate: Bool) {
        guard let service = characteristic.service,
              let s = services.firstIndex(where: { $0.id == service.uuid.uuidString }),
              let c = services[s].characteristics.firstIndex(where: { $0.id == Self.key(characteristic) })
        else { return }
        services[s].characteristics[c].value = characteristic.value.map(Self.describe)
        if countUpdate { services[s].characteristics[c].updates += 1 }
    }

    /// Short label like "77656C/6E400003" or "180D/2A37" so private channels stay distinguishable.
    private static func shortName(_ characteristic: CBCharacteristic) -> String {
        let service = characteristic.service?.uuid.uuidString ?? "?"
        let serviceLabel = service.count > 4 ? String(service.suffix(12).prefix(6)) : service
        let characteristicLabel = characteristic.uuid.uuidString.count > 4
            ? String(characteristic.uuid.uuidString.prefix(8)) : characteristic.uuid.uuidString
        return "\(serviceLabel)/\(characteristicLabel)"
    }

    private static func key(_ characteristic: CBCharacteristic) -> String {
        "\(characteristic.service?.uuid.uuidString ?? "?")/\(characteristic.uuid.uuidString)"
    }

    private static func describe(_ data: Data) -> String {
        let hex = data.map { String(format: "%02x", $0) }.joined(separator: " ")
        let printable = !data.isEmpty && data.allSatisfy { (0x20...0x7E).contains($0) }
        return printable ? "\(hex) \"\(String(decoding: data, as: UTF8.self))\"" : hex
    }

    private static func describe(_ properties: CBCharacteristicProperties) -> String {
        let names: [(CBCharacteristicProperties, String)] = [
            (.read, "read"), (.write, "write"), (.writeWithoutResponse, "writeNoResp"),
            (.notify, "notify"), (.indicate, "indicate"),
        ]
        return names.filter { properties.contains($0.0) }.map(\.1).joined(separator: ",")
    }
}

extension WatchInspector: @preconcurrency CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        if central.state == .poweredOn {
            search(central)
        } else {
            phase = .bluetoothUnavailable("Bluetooth state \(central.state.rawValue)")
        }
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        phase = .connected(peripheral.name ?? "watch")
        log.info("Attached to \(peripheral.name ?? "?")")
        peripheral.discoverServices(nil)
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        phase = .failed("Connect failed: \(error?.localizedDescription ?? "unknown")")
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        if peripheral == inspected {
            phase = .failed("Disconnected: \(error?.localizedDescription ?? "no error")")
        }
    }
}

extension WatchInspector: @preconcurrency CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        if let error { phase = .failed("Service discovery failed: \(error.localizedDescription)") }
        for service in peripheral.services ?? [] {
            services.append(Service(id: service.uuid.uuidString, uuid: service.uuid.uuidString, name: service.uuid.description))
            peripheral.discoverCharacteristics(nil, for: service)
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard let s = services.firstIndex(where: { $0.id == service.uuid.uuidString }) else { return }
        for characteristic in service.characteristics ?? [] {
            services[s].characteristics.append(Characteristic(
                id: Self.key(characteristic),
                uuid: characteristic.uuid.uuidString,
                name: characteristic.uuid.description,
                properties: Self.describe(characteristic.properties)))
            if characteristic.properties.contains(.read) {
                peripheral.readValue(for: characteristic)
            }
            let canListen = characteristic.properties.contains(.notify) || characteristic.properties.contains(.indicate)
            if canListen, Self.listenServices.contains(service.uuid.uuidString) {
                peripheral.setNotifyValue(true, for: characteristic)
            }
        }
        log.info("Service \(service.uuid.uuidString): \(service.characteristics?.count ?? 0) characteristics")
    }

    func peripheral(
        _ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?
    ) {
        let state = error.map { "refused (\($0.localizedDescription))" } ?? (characteristic.isNotifying ? "on" : "off")
        log.info("Listen \(characteristic.uuid.uuidString): \(state, privacy: .public)")
        guard let service = characteristic.service,
              let s = services.firstIndex(where: { $0.id == service.uuid.uuidString }),
              let c = services[s].characteristics.firstIndex(where: { $0.id == Self.key(characteristic) })
        else { return }
        services[s].characteristics[c].listening = state
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        if let error {
            log.error("Read \(characteristic.uuid.uuidString) failed: \(error.localizedDescription)")
            return
        }
        updateCharacteristic(characteristic, countUpdate: characteristic.isNotifying)
        guard characteristic.isNotifying, let value = characteristic.value else { return }
        let seconds = String(format: "%7.2f", Date().timeIntervalSince(listenStart))
        let channel = Self.shortName(characteristic)
        let message = "\(seconds) \(channel) \(Self.describe(value))"
        messages.append(message)
        if messages.count > Self.messageLimit { messages.removeFirst(messages.count - Self.messageLimit) }
        log.info("MSG \(message, privacy: .public)")
    }
}
