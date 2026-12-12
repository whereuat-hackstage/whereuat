package app.whereuat.beacon

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import java.util.UUID

/** JS API: `start(beaconId)`, `stop()`, `getState()`; events `onBeacon` ({ id, rssi }) and `onState` ({ state }). */
class WhereuatBeaconModule : Module() {
  private var beacon: Beacon? = null

  override fun definition() = ModuleDefinition {
    Name("WhereuatBeacon")

    Events("onBeacon", "onState")

    Function("getState") {
      beacon?.state ?: Beacon.stateOf(appContext.reactContext)
    }

    Function("start") { beaconId: String ->
      val context = appContext.reactContext ?: return@Function
      val current = beacon ?: Beacon(
        context.applicationContext,
        onBeacon = { id, rssi -> sendEvent("onBeacon", mapOf("id" to id, "rssi" to rssi)) },
        onState = { state -> sendEvent("onState", mapOf("state" to state)) },
      ).also { beacon = it }
      current.start(beaconId)
    }

    Function("stop") {
      beacon?.stop()
    }

    OnDestroy {
      beacon?.stop()
    }
  }
}

/**
 * Advertises our beacon id and listens for the ids of other WhereUAt phones (design §8.8). The id goes in the scan
 * response as service data, and is also readable over GATT, which is how iPhones in the background share theirs.
 * All Bluetooth work runs on the main looper, so the state below needs no locking.
 */
@SuppressLint("MissingPermission") // JS asks for the Bluetooth permissions before start(); SecurityException is caught.
class Beacon(
  private val context: Context,
  private val onBeacon: (String, Int) -> Unit,
  private val onState: (String) -> Unit,
) {
  companion object {
    val SERVICE_UUID: UUID = UUID.fromString("5c26801e-9d4c-4a59-8559-fcbedbe52049")
    val ID_UUID: UUID = UUID.fromString("324a4ea9-f748-4935-b8ba-0b7b235a71e7")
    private const val EMIT_INTERVAL_MS = 5_000L
    private const val ADDRESS_TTL_MS = 10 * 60_000L
    private const val MAX_CONNECTIONS = 3
    private const val CONNECT_TIMEOUT_MS = 10_000L
    private val ID = Regex("[0-9a-f]{16}")

    fun stateOf(context: Context?): String {
      val adapter = (context?.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        ?: return "unsupported"
      return if (adapter.isEnabled) "on" else "off"
    }
  }

  private val handler = Handler(Looper.getMainLooper())
  private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
  private var beaconId: String? = null
  private var gattServer: BluetoothGattServer? = null
  private var advertising = false
  private var scanning = false
  private val lastEmitted = HashMap<String, Long>()
  private val addresses = HashMap<String, Pair<String, Long>>()
  private val reading = HashMap<String, Pair<BluetoothGatt, Int>>()
  private var receiverRegistered = false
  var state: String = stateOf(context)
    private set

  private val stateReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      handler.post {
        when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
          BluetoothAdapter.STATE_ON -> {
            setState("on")
            beaconId?.let { restart() }
          }
          BluetoothAdapter.STATE_OFF -> {
            setState("off")
            advertising = false
            scanning = false
            gattServer = null
          }
        }
      }
    }
  }

  fun start(beaconId: String) {
    handler.post {
      if (!receiverRegistered) {
        context.registerReceiver(stateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        receiverRegistered = true
      }
      val changed = this.beaconId != beaconId
      this.beaconId = beaconId
      setState(stateOf(context))
      if (changed || !advertising || !scanning) restart()
    }
  }

  fun stop() {
    handler.post {
      if (receiverRegistered) {
        runCatching { context.unregisterReceiver(stateReceiver) }
        receiverRegistered = false
      }
      stopAll()
      beaconId = null
    }
  }

  private fun restart() {
    stopAll()
    val adapter = manager?.adapter ?: return setState("unsupported")
    if (!adapter.isEnabled) return setState("off")
    try {
      startGattServer()
      startAdvertising(adapter)
      startScanning(adapter)
    } catch (exception: SecurityException) {
      setState("unauthorized")
    }
  }

  private fun stopAll() {
    val adapter = manager?.adapter
    try {
      if (advertising) adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
      if (scanning) adapter?.bluetoothLeScanner?.stopScan(scanCallback)
      gattServer?.close()
      reading.values.forEach { it.first.close() }
    } catch (exception: SecurityException) {
      // Permission revoked: nothing is running anyway.
    } catch (exception: IllegalStateException) {
      // Bluetooth turned off meanwhile.
    }
    reading.clear()
    gattServer = null
    advertising = false
    scanning = false
  }

  // Advertising

  private fun idBytes(id: String) = ByteArray(8) { id.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

  private fun startGattServer() {
    val id = beaconId ?: return
    val server = manager?.openGattServer(context, object : BluetoothGattServerCallback() {
      override fun onCharacteristicReadRequest(
        device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic,
      ) {
        val value = (beaconId ?: id).toByteArray(Charsets.UTF_8)
        val slice = if (offset < value.size) value.copyOfRange(offset, value.size) else ByteArray(0)
        try {
          gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
        } catch (exception: SecurityException) {
          // Permission revoked while serving the read.
        }
      }
    }) ?: return
    val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
    service.addCharacteristic(
      BluetoothGattCharacteristic(
        ID_UUID, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ,
      ),
    )
    server.addService(service)
    gattServer = server
  }

  private val advertiseCallback = object : AdvertiseCallback() {
    override fun onStartFailure(errorCode: Int) {
      advertising = false
    }
  }

  private fun startAdvertising(adapter: BluetoothAdapter) {
    val id = beaconId ?: return
    val advertiser = adapter.bluetoothLeAdvertiser ?: return
    val settings = AdvertiseSettings.Builder()
      .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
      .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
      .setConnectable(true)
      .build()
    val data = AdvertiseData.Builder().addServiceUuid(ParcelUuid(SERVICE_UUID)).build()
    val scanResponse = AdvertiseData.Builder().addServiceData(ParcelUuid(SERVICE_UUID), idBytes(id)).build()
    advertiser.startAdvertising(settings, data, scanResponse, advertiseCallback)
    advertising = true
  }

  // Scanning

  private val scanCallback = object : ScanCallback() {
    override fun onScanResult(callbackType: Int, result: ScanResult) {
      handler.post { discovered(result) }
    }

    override fun onBatchScanResults(results: MutableList<ScanResult>) {
      handler.post { results.forEach(::discovered) }
    }

    override fun onScanFailed(errorCode: Int) {
      handler.post { scanning = false }
    }
  }

  private fun startScanning(adapter: BluetoothAdapter) {
    val scanner = adapter.bluetoothLeScanner ?: return
    val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build()
    val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build()
    scanner.startScan(listOf(filter), settings, scanCallback)
    scanning = true
  }

  private fun discovered(result: ScanResult) {
    val now = System.currentTimeMillis()
    val address = result.device.address
    val record = result.scanRecord
    val serviceData = record?.getServiceData(ParcelUuid(SERVICE_UUID))
    val id = when {
      serviceData != null && serviceData.size == 8 -> serviceData.joinToString("") { "%02x".format(it) }
      record?.deviceName?.matches(ID) == true -> record.deviceName
      else -> addresses[address]?.takeIf { now - it.second < ADDRESS_TTL_MS }?.first
    }
    if (id != null) {
      addresses[address] = id to now
      emit(id, result.rssi)
    } else if (!reading.containsKey(address) && reading.size < MAX_CONNECTIONS) {
      read(result.device, result.rssi)
    }
  }

  /** An iPhone in the background doesn't advertise its id: connect and read it. */
  private fun read(device: BluetoothDevice, rssi: Int) {
    val address = device.address
    val gatt = try {
      device.connectGatt(context, false, object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
          handler.post {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
              safely { gatt.discoverServices() }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
              finish(address)
            }
          }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
          handler.post {
            val characteristic = gatt.getService(SERVICE_UUID)?.getCharacteristic(ID_UUID)
            if (characteristic == null) finish(address) else safely { gatt.readCharacteristic(characteristic) }
          }
        }

        // Android 12 and older call this one.
        @Suppress("OVERRIDE_DEPRECATION")
        override fun onCharacteristicRead(
          gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int,
        ) {
          @Suppress("DEPRECATION")
          val value = characteristic.value
          handler.post { onRead(address, value, status, rssi) }
        }

        override fun onCharacteristicRead(
          gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int,
        ) {
          handler.post { onRead(address, value, status, rssi) }
        }
      }, BluetoothDevice.TRANSPORT_LE)
    } catch (exception: SecurityException) {
      null
    } ?: return
    reading[address] = gatt to rssi
    handler.postDelayed({ if (reading[address]?.first === gatt) finish(address) }, CONNECT_TIMEOUT_MS)
  }

  private fun onRead(address: String, value: ByteArray?, status: Int, rssi: Int) {
    val id = value?.toString(Charsets.UTF_8)
    if (status == BluetoothGatt.GATT_SUCCESS && id != null && id.matches(ID)) {
      addresses[address] = id to System.currentTimeMillis()
      emit(id, rssi)
    }
    finish(address)
  }

  private fun finish(address: String) {
    val gatt = reading.remove(address)?.first ?: return
    safely {
      gatt.disconnect()
      gatt.close()
    }
  }

  private fun safely(block: () -> Unit) {
    try {
      block()
    } catch (exception: SecurityException) {
      // Permission revoked meanwhile.
    }
  }

  private fun emit(id: String, rssi: Int) {
    if (id == beaconId) return
    val now = System.currentTimeMillis()
    val last = lastEmitted[id]
    if (last != null && now - last < EMIT_INTERVAL_MS) return
    lastEmitted[id] = now
    if (lastEmitted.size > 1_000) lastEmitted.entries.removeIf { now - it.value >= EMIT_INTERVAL_MS }
    if (addresses.size > 1_000) addresses.entries.removeIf { now - it.value.second >= ADDRESS_TTL_MS }
    onBeacon(id, rssi)
  }

  private fun setState(newState: String) {
    if (newState != state) {
      state = newState
      onState(newState)
    }
  }
}
