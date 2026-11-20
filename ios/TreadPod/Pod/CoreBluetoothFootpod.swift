@preconcurrency import CoreBluetooth
import Foundation
import os

private let log = Logger(subsystem: Bundle.main.bundleIdentifier ?? "treadpod", category: "pod")

/// Advertises the phone as a running footpod (RSC service 0x1814) named "TreadPod".
@MainActor
final class CoreBluetoothFootpod: NSObject, Footpod {
    private static let serviceUUID = CBUUID(string: "1814")
    private static let measurementUUID = CBUUID(string: "2A53")
    private static let featureUUID = CBUUID(string: "2A54")
    private static let locationUUID = CBUUID(string: "2A5D")
    private static let localName = "TreadPod"
    private static let featureValue = Data([0x02, 0x00])
    private static let locationValue = Data([0x02])

    let statusUpdates: AsyncStream<PodStatus>
    private let statusContinuation: AsyncStream<PodStatus>.Continuation
    private var manager: CBPeripheralManager?
    private var measurement: CBMutableCharacteristic?
    private var subscribers: Set<UUID> = []
    private var serviceAdded = false

    override init() {
        (statusUpdates, statusContinuation) = AsyncStream.makeStream(bufferingPolicy: .bufferingNewest(8))
        super.init()
        statusContinuation.yield(.starting)
    }

    func start() {
        guard manager == nil else { return }
        manager = CBPeripheralManager(delegate: self, queue: .main)
    }

    func send(_ value: RSCMeasurement) {
        guard let manager, let measurement, !subscribers.isEmpty else { return }
        // If the send queue is full this returns false; the next tick sends fresh data anyway.
        _ = manager.updateValue(value.encoded, for: measurement, onSubscribedCentrals: nil)
    }

    private func publishConnectionStatus() {
        statusContinuation.yield(subscribers.isEmpty ? .advertising : .connected)
    }

    private func setUpService(on manager: CBPeripheralManager) {
        guard !serviceAdded else {
            startAdvertising(manager)
            return
        }
        let measurement = CBMutableCharacteristic(
            type: Self.measurementUUID, properties: [.notify], value: nil, permissions: [])
        let feature = CBMutableCharacteristic(
            type: Self.featureUUID, properties: [.read], value: nil, permissions: [.readable])
        let location = CBMutableCharacteristic(
            type: Self.locationUUID, properties: [.read], value: nil, permissions: [.readable])
        let service = CBMutableService(type: Self.serviceUUID, primary: true)
        service.characteristics = [measurement, feature, location]
        self.measurement = measurement
        manager.add(service)
    }

    private func startAdvertising(_ manager: CBPeripheralManager) {
        guard !manager.isAdvertising else { return }
        manager.startAdvertising([
            CBAdvertisementDataServiceUUIDsKey: [Self.serviceUUID],
            CBAdvertisementDataLocalNameKey: Self.localName,
        ])
    }
}

extension CoreBluetoothFootpod: @preconcurrency CBPeripheralManagerDelegate {
    func peripheralManagerDidUpdateState(_ peripheral: CBPeripheralManager) {
        log.info("Bluetooth state \(peripheral.state.rawValue)")
        switch peripheral.state {
        case .poweredOn:
            setUpService(on: peripheral)
        case .poweredOff:
            subscribers.removeAll()
            statusContinuation.yield(.bluetoothOff)
        case .unauthorized:
            statusContinuation.yield(.unauthorized)
        case .unsupported:
            statusContinuation.yield(.unsupported)
        default:
            statusContinuation.yield(.starting)
        }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didAdd service: CBService, error: Error?) {
        if let error {
            log.error("Adding service failed: \(error.localizedDescription)")
            statusContinuation.yield(.failed("Adding service failed: \(error.localizedDescription)"))
            return
        }
        log.info("Service added")
        serviceAdded = true
        startAdvertising(peripheral)
    }

    func peripheralManagerDidStartAdvertising(_ peripheral: CBPeripheralManager, error: Error?) {
        if let error {
            log.error("Advertising failed: \(error.localizedDescription)")
            statusContinuation.yield(.failed("Advertising failed: \(error.localizedDescription)"))
        } else {
            log.info("Advertising as TreadPod")
            publishConnectionStatus()
        }
    }

    func peripheralManager(
        _ peripheral: CBPeripheralManager, central: CBCentral, didSubscribeTo characteristic: CBCharacteristic
    ) {
        log.info(">>> Watch subscribed: \(central.identifier) maxUpdate \(central.maximumUpdateValueLength)")
        subscribers.insert(central.identifier)
        publishConnectionStatus()
    }

    func peripheralManager(
        _ peripheral: CBPeripheralManager, central: CBCentral, didUnsubscribeFrom characteristic: CBCharacteristic
    ) {
        log.info("<<< Watch unsubscribed: \(central.identifier)")
        subscribers.remove(central.identifier)
        publishConnectionStatus()
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didReceiveRead request: CBATTRequest) {
        let value: Data? = switch request.characteristic.uuid {
        case Self.featureUUID: Self.featureValue
        case Self.locationUUID: Self.locationValue
        default: nil
        }
        log.info("Read \(request.characteristic.uuid) from \(request.central.identifier)")
        guard let value, request.offset <= value.count else {
            peripheral.respond(to: request, withResult: value == nil ? .attributeNotFound : .invalidOffset)
            return
        }
        request.value = value.subdata(in: request.offset..<value.count)
        peripheral.respond(to: request, withResult: .success)
    }
}
