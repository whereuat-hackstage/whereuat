import CoreBluetooth
import ExpoModulesCore

/// JS API: `start(beaconId)`, `stop()`, `getState()`; events `onBeacon` ({ id, rssi }) and `onState` ({ state }).
public class WhereuatBeaconModule: Module {
  private lazy var beacon = Beacon(
    onBeacon: { [weak self] id, rssi in self?.sendEvent("onBeacon", ["id": id, "rssi": rssi]) },
    onState: { [weak self] state in self?.sendEvent("onState", ["state": state]) }
  )

  public func definition() -> ModuleDefinition {
    Name("WhereuatBeacon")

    Events("onBeacon", "onState")

    Function("getState") { () -> String in
      self.beacon.state
    }

    Function("start") { (beaconId: String) in
      self.beacon.start(beaconId: beaconId)
    }

    Function("stop") {
      self.beacon.stop()
    }
  }
}

/// Advertises our beacon id and listens for the ids of other WhereUAt phones (design §8.8).
///
/// The id travels three ways, because iOS limits what goes into an advertisement:
/// - as the local name, when we're in the foreground;
/// - as service data, which Android phones add to their scan response;
/// - as a readable GATT characteristic, read over a short connection when neither is there
///   (iOS drops the local name while the app is in the background).
final class Beacon: NSObject, CBPeripheralManagerDelegate, CBCentralManagerDelegate, CBPeripheralDelegate {
  static let serviceUUID = CBUUID(string: "5C26801E-9D4C-4A59-8559-FCBEDBE52049")
  static let idUUID = CBUUID(string: "324A4EA9-F748-4935-B8BA-0B7B235A71E7")
  /// iOS reports a peripheral once per scan in the background, so the scan restarts this often.
  private static let rescanInterval: TimeInterval = 20
  /// Don't pass the same id to JS more often than this.
  private static let emitInterval: TimeInterval = 5
  /// A peripheral identifier keeps mapping to the id we read from it for this long.
  private static let identifierTTL: TimeInterval = 10 * 60
  private static let maxConnections = 3
  private static let connectTimeout: TimeInterval = 10

  private let queue = DispatchQueue(label: "app.whereuat.beacon")
  private let onBeacon: (String, Int) -> Void
  private let onState: (String) -> Void
  private var peripheralManager: CBPeripheralManager?
  private var centralManager: CBCentralManager?
  private var beaconId: String?
  private var serviceAdded = false
  private var rescanTimer: DispatchSourceTimer?
  private var lastEmitted: [String: Date] = [:]
  private var identifiers: [UUID: (id: String, at: Date)] = [:]
  /// Peripherals we're reading the id from, with the signal strength they were heard at.
  private var reading: [UUID: (peripheral: CBPeripheral, rssi: Int)] = [:]
  private var currentState = "unknown"

  init(onBeacon: @escaping (String, Int) -> Void, onState: @escaping (String) -> Void) {
    self.onBeacon = onBeacon
    self.onState = onState
  }

  var state: String {
    queue.sync { currentState }
  }

  func start(beaconId: String) {
    queue.async {
      let changed = self.beaconId != beaconId
      self.beaconId = beaconId
      if self.peripheralManager == nil {
        // Creating the managers shows the Bluetooth permission prompt the first time.
        self.peripheralManager = CBPeripheralManager(delegate: self, queue: self.queue)
        self.centralManager = CBCentralManager(delegate: self, queue: self.queue)
      } else if changed {
        self.restartAdvertising()
      }
    }
  }

  func stop() {
    queue.async {
      self.rescanTimer?.cancel()
      self.rescanTimer = nil
      if let central = self.centralManager {
        if central.state == .poweredOn {
          central.stopScan()
        }
        for entry in self.reading.values {
          central.cancelPeripheralConnection(entry.peripheral)
        }
      }
      if let peripheral = self.peripheralManager, peripheral.state == .poweredOn {
        peripheral.stopAdvertising()
        peripheral.removeAllServices()
      }
      self.reading.removeAll()
      self.serviceAdded = false
      self.peripheralManager?.delegate = nil
      self.centralManager?.delegate = nil
      self.peripheralManager = nil
      self.centralManager = nil
      self.beaconId = nil
    }
  }

  // MARK: Advertising

  func peripheralManagerDidUpdateState(_ peripheral: CBPeripheralManager) {
    report(peripheral.state)
    if peripheral.state == .poweredOn {
      restartAdvertising()
    } else {
      serviceAdded = false
    }
  }

  private func restartAdvertising() {
    guard let manager = peripheralManager, manager.state == .poweredOn, let id = beaconId else { return }
    manager.stopAdvertising()
    manager.removeAllServices()
    let characteristic = CBMutableCharacteristic(
      type: Beacon.idUUID, properties: [.read], value: Data(id.utf8), permissions: [.readable])
    let service = CBMutableService(type: Beacon.serviceUUID, primary: true)
    service.characteristics = [characteristic]
    serviceAdded = false
    manager.add(service)
  }

  func peripheralManager(_ peripheral: CBPeripheralManager, didAdd service: CBService, error: Error?) {
    guard error == nil, let id = beaconId else { return }
    serviceAdded = true
    peripheral.startAdvertising([
      CBAdvertisementDataServiceUUIDsKey: [Beacon.serviceUUID],
      CBAdvertisementDataLocalNameKey: id,
    ])
  }

  // MARK: Scanning

  func centralManagerDidUpdateState(_ central: CBCentralManager) {
    report(central.state)
    if central.state == .poweredOn {
      scan()
      if rescanTimer == nil {
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + Beacon.rescanInterval, repeating: Beacon.rescanInterval)
        timer.setEventHandler { [weak self] in self?.scan() }
        timer.resume()
        rescanTimer = timer
      }
    } else {
      reading.removeAll()
    }
  }

  private func scan() {
    guard let central = centralManager, central.state == .poweredOn else { return }
    central.stopScan()
    central.scanForPeripherals(
      withServices: [Beacon.serviceUUID],
      options: [CBCentralManagerScanOptionAllowDuplicatesKey: true])
    let now = Date()
    identifiers = identifiers.filter { now.timeIntervalSince($0.value.at) < Beacon.identifierTTL }
    lastEmitted = lastEmitted.filter { now.timeIntervalSince($0.value) < Beacon.emitInterval }
  }

  func centralManager(
    _ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
    advertisementData: [String: Any], rssi RSSI: NSNumber
  ) {
    let rssi = RSSI.intValue
    // 127 means the signal strength isn't available.
    guard rssi < 0 else { return }
    if let id = Beacon.idFromAdvertisement(advertisementData) {
      identifiers[peripheral.identifier] = (id, Date())
      emit(id, rssi)
    } else if let known = identifiers[peripheral.identifier] {
      emit(known.id, rssi)
    } else if reading[peripheral.identifier] == nil && reading.count < Beacon.maxConnections {
      reading[peripheral.identifier] = (peripheral, rssi)
      peripheral.delegate = self
      central.connect(peripheral, options: nil)
      queue.asyncAfter(deadline: .now() + Beacon.connectTimeout) { [weak self] in
        guard let self, self.reading[peripheral.identifier] != nil else { return }
        self.finishReading(peripheral)
      }
    }
  }

  static func idFromAdvertisement(_ data: [String: Any]) -> String? {
    if let serviceData = data[CBAdvertisementDataServiceDataKey] as? [CBUUID: Data],
      let bytes = serviceData[serviceUUID], bytes.count == 8
    {
      return bytes.map { String(format: "%02x", $0) }.joined()
    }
    if let name = data[CBAdvertisementDataLocalNameKey] as? String, isBeaconId(name) {
      return name
    }
    return nil
  }

  static func isBeaconId(_ value: String) -> Bool {
    value.count == 16 && value.allSatisfy { ("0"..."9").contains($0) || ("a"..."f").contains($0) }
  }

  func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
    peripheral.discoverServices([Beacon.serviceUUID])
  }

  func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
    reading.removeValue(forKey: peripheral.identifier)
  }

  func centralManager(
    _ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?
  ) {
    reading.removeValue(forKey: peripheral.identifier)
  }

  func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
    guard let service = peripheral.services?.first(where: { $0.uuid == Beacon.serviceUUID }) else {
      finishReading(peripheral)
      return
    }
    peripheral.discoverCharacteristics([Beacon.idUUID], for: service)
  }

  func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
    guard let characteristic = service.characteristics?.first(where: { $0.uuid == Beacon.idUUID }) else {
      finishReading(peripheral)
      return
    }
    peripheral.readValue(for: characteristic)
  }

  func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
    if let value = characteristic.value, let id = String(data: value, encoding: .utf8), Beacon.isBeaconId(id),
      let entry = reading[peripheral.identifier]
    {
      identifiers[peripheral.identifier] = (id, Date())
      emit(id, entry.rssi)
    }
    finishReading(peripheral)
  }

  private func finishReading(_ peripheral: CBPeripheral) {
    reading.removeValue(forKey: peripheral.identifier)
    centralManager?.cancelPeripheralConnection(peripheral)
  }

  // MARK: Helpers

  private func emit(_ id: String, _ rssi: Int) {
    guard id != beaconId else { return }
    let now = Date()
    if let last = lastEmitted[id], now.timeIntervalSince(last) < Beacon.emitInterval { return }
    lastEmitted[id] = now
    onBeacon(id, rssi)
  }

  private func report(_ state: CBManagerState) {
    let name: String
    switch state {
    case .poweredOn: name = "on"
    case .poweredOff: name = "off"
    case .unauthorized: name = "unauthorized"
    case .unsupported: name = "unsupported"
    default: name = "unknown"
    }
    if name != currentState {
      currentState = name
      onState(name)
    }
  }
}
