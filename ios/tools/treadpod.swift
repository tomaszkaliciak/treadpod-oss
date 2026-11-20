// TreadPod: makes this Mac pretend to be a Bluetooth running foot pod (RSC service 0x1814).
// Type a speed in mph and press Enter; the watch should show the matching pace.
// Commands: "7.5" sets mph, "c 175" sets cadence, "0" stops, "q" quits.

import CoreBluetooth
import Foundation

let rscService = CBUUID(string: "1814")
let measurementUUID = CBUUID(string: "2A53")
let featureUUID = CBUUID(string: "2A54")
let locationUUID = CBUUID(string: "2A5D")

final class TreadPod: NSObject, CBPeripheralManagerDelegate {
    var manager: CBPeripheralManager!
    var measurement: CBMutableCharacteristic!
    var mph = 6.0
    var cadence: UInt8 = 170
    var distanceMeters = 0.0

    override init() {
        super.init()
        manager = CBPeripheralManager(delegate: self, queue: nil)
    }

    func peripheralManagerDidUpdateState(_ peripheral: CBPeripheralManager) {
        guard peripheral.state == .poweredOn else {
            print("Bluetooth not ready (state \(peripheral.state.rawValue)). Check it is on and Terminal has Bluetooth permission.")
            return
        }
        measurement = CBMutableCharacteristic(type: measurementUUID, properties: [.notify], value: nil, permissions: [])
        let feature = CBMutableCharacteristic(type: featureUUID, properties: [.read], value: Data([0x02, 0x00]), permissions: [.readable])
        let location = CBMutableCharacteristic(type: locationUUID, properties: [.read], value: Data([0x02]), permissions: [.readable])
        let service = CBMutableService(type: rscService, primary: true)
        service.characteristics = [measurement, feature, location]
        peripheral.add(service)
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didAdd service: CBService, error: Error?) {
        if let error {
            print("Adding service failed: \(error)")
            return
        }
        peripheral.startAdvertising([
            CBAdvertisementDataServiceUUIDsKey: [rscService],
            CBAdvertisementDataLocalNameKey: "TreadPod",
        ])
    }

    func peripheralManagerDidStartAdvertising(_ peripheral: CBPeripheralManager, error: Error?) {
        if let error {
            print("Advertising failed: \(error)")
        } else {
            print("Advertising as a foot pod. Pair it from the watch now. Current speed: \(mph) mph")
        }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, central: CBCentral, didSubscribeTo characteristic: CBCharacteristic) {
        print(">>> Watch subscribed to speed updates (\(central.identifier))")
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, central: CBCentral, didUnsubscribeFrom characteristic: CBCharacteristic) {
        print("<<< Watch unsubscribed")
    }

    func tick() {
        guard let measurement else { return }
        let metersPerSecond = mph * 0.44704
        distanceMeters += metersPerSecond
        var data = Data([0x02]) // flags: total distance present, running
        let speed = UInt16(min(metersPerSecond * 256, 65535))
        data.append(contentsOf: [UInt8(speed & 0xFF), UInt8(speed >> 8)])
        data.append(mph > 0 ? cadence : 0)
        let distance = UInt32(distanceMeters * 10)
        data.append(contentsOf: [UInt8(distance & 0xFF), UInt8((distance >> 8) & 0xFF), UInt8((distance >> 16) & 0xFF), UInt8(distance >> 24)])
        manager.updateValue(data, for: measurement, onSubscribedCentrals: nil)
    }
}

let pod = TreadPod()
Timer.scheduledTimer(withTimeInterval: 1.0, repeats: true) { _ in pod.tick() }

Thread {
    while let line = readLine()?.trimmingCharacters(in: .whitespaces) {
        if line == "q" { exit(0) }
        if line.hasPrefix("c "), let value = UInt8(line.dropFirst(2)) {
            DispatchQueue.main.async { pod.cadence = value; print("Cadence \(value) spm") }
        } else if let value = Double(line) {
            DispatchQueue.main.async {
                pod.mph = value
                let pace = value > 0 ? String(format: "%d:%02d /mi", Int(60 / value), Int((60 / value).truncatingRemainder(dividingBy: 1) * 60)) : "stopped"
                print("Speed \(value) mph (\(pace))")
            }
        } else {
            print("Type a speed in mph (e.g. 7.5), 'c 175' for cadence, or q to quit")
        }
    }
}.start()

RunLoop.main.run()
