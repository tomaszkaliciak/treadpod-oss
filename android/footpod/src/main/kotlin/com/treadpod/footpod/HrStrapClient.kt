package com.treadpod.footpod

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

sealed interface HrStrapStatus {
    data object Disconnected : HrStrapStatus
    data object NotSelected : HrStrapStatus
    data object Scanning : HrStrapStatus
    data object Connecting : HrStrapStatus
    data class Connected(val name: String) : HrStrapStatus
}

data class DiscoveredHrStrap(
    val address: String,
    val name: String,
    val rssi: Int
)

/**
 * BLE Central client for standard Heart Rate straps (0x180D / 0x2A37),
 * e.g. CooSpo H9Z or Polar H10 in multi-BLE mode. Connects only to the
 * user-selected MAC address so nearby gym straps cannot hijack the session.
 */
@SuppressLint("MissingPermission")
class HrStrapClient(
    private val context: Context
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _heartRateBpm = MutableStateFlow<Int?>(null)
    val heartRateBpm: StateFlow<Int?> = _heartRateBpm.asStateFlow()

    private val _status = MutableStateFlow<HrStrapStatus>(HrStrapStatus.Disconnected)
    val status: StateFlow<HrStrapStatus> = _status.asStateFlow()

    private val _discoveredStraps = MutableStateFlow<List<DiscoveredHrStrap>>(emptyList())
    val discoveredStraps: StateFlow<List<DiscoveredHrStrap>> = _discoveredStraps.asStateFlow()

    private var targetAddress: String? = null
    private var started = false
    private var discovering = false
    private var scanning = false
    private var scanner: BluetoothLeScanner? = null
    private var activeGatt: BluetoothGatt? = null
    private var connectedName: String = "HR Strap"
    private val discoveredMap = LinkedHashMap<String, DiscoveredHrStrap>()

    private val reconnectRunnable = Runnable {
        if (started && targetAddress != null && activeGatt == null && !scanning) {
            beginScan()
        }
    }

    fun setTargetAddress(address: String?) {
        runOnMain {
            if (targetAddress == address) return@runOnMain
            targetAddress = address
            if (!started) return@runOnMain
            mainHandler.removeCallbacks(reconnectRunnable)
            if (activeGatt != null && activeGatt?.device?.address != address) {
                closeGatt()
                _heartRateBpm.value = null
            }
            if (address == null) {
                if (!discovering) stopScan()
                _status.value = HrStrapStatus.NotSelected
            } else if (activeGatt == null) {
                beginScan()
            }
        }
    }

    fun start() {
        runOnMain {
            if (started) return@runOnMain
            started = true
            if (!hasPermissions()) {
                _status.value = HrStrapStatus.Disconnected
                return@runOnMain
            }
            if (targetAddress == null) {
                _status.value = HrStrapStatus.NotSelected
                return@runOnMain
            }
            beginScan()
        }
    }

    fun stop() {
        runOnMain {
            if (!started && activeGatt == null && (!scanning || discovering)) return@runOnMain
            started = false
            mainHandler.removeCallbacks(reconnectRunnable)
            if (!discovering) stopScan()
            closeGatt()
            _heartRateBpm.value = null
            _status.value = HrStrapStatus.Disconnected
        }
    }

    /** Starts scanning for nearby 0x180D HR straps for the Settings picker. */
    fun startDiscovery() {
        runOnMain {
            discovering = true
            discoveredMap.clear()
            _discoveredStraps.value = emptyList()
            if (!hasPermissions()) return@runOnMain
            beginScan()
        }
    }

    /** Stops the Settings picker scan and restores normal target scanning if active. */
    fun stopDiscovery() {
        runOnMain {
            if (!discovering) return@runOnMain
            discovering = false
            if (!started || targetAddress == null || activeGatt != null) {
                stopScan()
            }
        }
    }

    private fun beginScan() {
        if (scanning) return
        if (!discovering && (!started || targetAddress == null)) return
        val adapter = bluetoothAdapter()
        val leScanner = adapter?.bluetoothLeScanner
        if (adapter == null || !adapter.isEnabled || leScanner == null) {
            if (started) _status.value = HrStrapStatus.Disconnected
            return
        }
        scanner = leScanner
        scanning = true
        if (started && activeGatt == null) {
            _status.value = HrStrapStatus.Scanning
        }
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(HR_SERVICE_UUID))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(
                if (discovering) ScanSettings.SCAN_MODE_LOW_LATENCY
                else ScanSettings.SCAN_MODE_LOW_POWER
            )
            .build()
        try {
            leScanner.startScan(listOf(filter), settings, scanCallback)
            logInfo("Scanning for BLE HR strap (0x180D)")
        } catch (_: SecurityException) {
            scanning = false
            if (started) _status.value = HrStrapStatus.Disconnected
        } catch (_: Exception) {
            scanning = false
            if (started) _status.value = HrStrapStatus.Disconnected
        }
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        try {
            scanner?.stopScan(scanCallback)
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
        scanner = null
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val address = device.address ?: return
            val name = result.scanRecord?.deviceName ?: device.name ?: "HR Strap"
            val rssi = result.rssi
            runOnMain {
                if (discovering) {
                    discoveredMap[address] = DiscoveredHrStrap(
                        address = address,
                        name = name,
                        rssi = rssi
                    )
                    _discoveredStraps.value = discoveredMap.values.sortedByDescending { it.rssi }
                }
                if (started && activeGatt == null && targetAddress == address) {
                    if (!discovering) stopScan()
                    connectedName = name
                    connect(device)
                }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            runOnMain {
                scanning = false
                if (started && activeGatt == null) {
                    _status.value = HrStrapStatus.Disconnected
                }
            }
        }
    }

    private fun connect(device: BluetoothDevice) {
        if (!started) return
        _status.value = HrStrapStatus.Connecting
        try {
            activeGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (_: SecurityException) {
            _status.value = HrStrapStatus.Disconnected
        } catch (_: Exception) {
            _status.value = HrStrapStatus.Disconnected
        }
    }

    private fun closeGatt() {
        val gatt = activeGatt
        activeGatt = null
        if (gatt != null) {
            try {
                gatt.disconnect()
                gatt.close()
            } catch (_: Exception) {
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            runOnMain {
                if (gatt !== activeGatt) return@runOnMain
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    try {
                        gatt.discoverServices()
                    } catch (_: SecurityException) {
                        closeGatt()
                        _status.value = HrStrapStatus.Disconnected
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                    closeGatt()
                    _heartRateBpm.value = null
                    _status.value = if (targetAddress == null) HrStrapStatus.NotSelected else HrStrapStatus.Disconnected
                    if (started && targetAddress != null) {
                        mainHandler.removeCallbacks(reconnectRunnable)
                        mainHandler.postDelayed(reconnectRunnable, RECONNECT_DELAY_MS)
                    }
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            runOnMain {
                if (gatt !== activeGatt) return@runOnMain
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    closeGatt()
                    if (started && targetAddress != null) {
                        mainHandler.postDelayed(reconnectRunnable, RECONNECT_DELAY_MS)
                    }
                    return@runOnMain
                }
                val char = gatt.getService(HR_SERVICE_UUID)?.getCharacteristic(HR_MEASUREMENT_UUID)
                if (char == null) {
                    closeGatt()
                    return@runOnMain
                }
                gatt.setCharacteristicNotification(char, true)
                val cccd = char.getDescriptor(CCCD_UUID)
                if (cccd != null) {
                    val startedWrite = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                            android.bluetooth.BluetoothStatusCodes.SUCCESS
                    } else {
                        @Suppress("DEPRECATION")
                        cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        @Suppress("DEPRECATION")
                        gatt.writeDescriptor(cccd)
                    }
                    if (!startedWrite) {
                        logInfo("HR strap CCCD write failed to start for $connectedName")
                        closeGatt()
                        _status.value = HrStrapStatus.Disconnected
                        if (started && targetAddress != null) {
                            mainHandler.postDelayed(reconnectRunnable, RECONNECT_DELAY_MS)
                        }
                    }
                } else {
                    _status.value = HrStrapStatus.Connected(connectedName)
                    logInfo("Connected to HR strap (no CCCD): $connectedName ($targetAddress)")
                }
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            runOnMain {
                if (gatt !== activeGatt) return@runOnMain
                if (descriptor.uuid == CCCD_UUID) {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        _status.value = HrStrapStatus.Connected(connectedName)
                        logInfo("Connected to HR strap: $connectedName ($targetAddress)")
                    } else {
                        logInfo("HR strap CCCD write failed status=$status")
                        closeGatt()
                        _status.value = HrStrapStatus.Disconnected
                        if (started && targetAddress != null) {
                            mainHandler.postDelayed(reconnectRunnable, RECONNECT_DELAY_MS)
                        }
                    }
                }
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            val bpm = parseHeartRateMeasurement(value) ?: return
            runOnMain {
                if (gatt !== activeGatt) return@runOnMain
                _heartRateBpm.value = bpm
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            @Suppress("DEPRECATION")
            val copy = characteristic.value?.copyOf() ?: return
            val bpm = parseHeartRateMeasurement(copy) ?: return
            runOnMain {
                if (gatt !== activeGatt) return@runOnMain
                _heartRateBpm.value = bpm
            }
        }
    }

    private fun bluetoothAdapter(): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun hasPermissions(): Boolean {
        val required = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return required.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun logInfo(message: String) {
        try {
            Log.i(TAG, message)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "HrStrapClient"
        private const val RECONNECT_DELAY_MS = 2_000L
        val HR_SERVICE_UUID: UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
        val HR_MEASUREMENT_UUID: UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** Parses standard BLE Heart Rate Measurement (0x2A37) payload to BPM. */
        fun parseHeartRateMeasurement(bytes: ByteArray): Int? {
            if (bytes.size < 2) return null
            val flags = bytes[0].toInt() and 0xFF
            val is16Bit = (flags and 0x01) != 0
            return if (is16Bit) {
                if (bytes.size < 3) return null
                (bytes[1].toInt() and 0xFF) or ((bytes[2].toInt() and 0xFF) shl 8)
            } else {
                bytes[1].toInt() and 0xFF
            }
        }
    }
}
