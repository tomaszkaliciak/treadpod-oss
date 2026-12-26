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
import android.bluetooth.BluetoothStatusCodes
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
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.UUID
import kotlin.math.roundToInt

/**
 * BLE Central client that connects to the M5NanoC6 footpod bridge ("TreadPod M5")
 * and forwards the target speed so the watch can pair with the M5NanoC6 without
 * conflicting with the COROS app on the phone.
 */
@SuppressLint("MissingPermission")
class M5PodBridge(
    private val context: Context
) : Footpod {

    private val mainHandler = Handler(Looper.getMainLooper())

    private val _statusUpdates = MutableSharedFlow<PodStatus>(
        replay = 1,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    ).apply { tryEmit(PodStatus.Starting) }

    override val statusUpdates: SharedFlow<PodStatus> = _statusUpdates.asSharedFlow()

    private var started = false
    private var scanning = false
    private var scanner: BluetoothLeScanner? = null
    private var activeGatt: BluetoothGatt? = null
    private var speedChar: BluetoothGattCharacteristic? = null
    private var statusChar: BluetoothGattCharacteristic? = null

    private var latestSpeedCentiKph: Int = 0
    private var lastSentSpeedCentiKph: Int = -1
    private var lastConfirmedSpeedCentiKph: Int = -1
    private var pendingSpeedWriteAfterDescriptor = false

    private val _externalSpeedResets = MutableSharedFlow<Double>(
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    /** Emits when the M5NanoC6 physical button resets speed to 0.0 km/h. */
    val externalSpeedResets: SharedFlow<Double> = _externalSpeedResets.asSharedFlow()

    private val reconnectRunnable = Runnable {
        if (started && activeGatt == null && !scanning) {
            beginScan()
        }
    }

    private val retryWriteRunnable = Runnable {
        if (started && activeGatt != null && speedChar != null && latestSpeedCentiKph != lastSentSpeedCentiKph) {
            writeSpeed(latestSpeedCentiKph)
        }
    }

    private val keepAliveRunnable = object : Runnable {
        override fun run() {
            if (!started || activeGatt == null || speedChar == null) return
            if (latestSpeedCentiKph != lastSentSpeedCentiKph ||
                (statusChar != null && lastConfirmedSpeedCentiKph != latestSpeedCentiKph)
            ) {
                writeSpeed(latestSpeedCentiKph)
            }
            mainHandler.postDelayed(this, KEEP_ALIVE_INTERVAL_MS)
        }
    }

    override fun start() {
        runOnMain {
            if (started) return@runOnMain
            started = true
            lastSentSpeedCentiKph = -1
            lastConfirmedSpeedCentiKph = -1
            if (!hasBleScanAndConnectPermissions()) {
                emitStatus(PodStatus.Unauthorized)
                return@runOnMain
            }
            val adapter = bluetoothAdapter()
            if (adapter == null) {
                emitStatus(PodStatus.Unsupported)
                return@runOnMain
            }
            if (!adapter.isEnabled) {
                emitStatus(PodStatus.BluetoothOff)
                return@runOnMain
            }
            beginScan()
        }
    }

    override fun stop() {
        runOnMain {
            if (!started && activeGatt == null && !scanning) return@runOnMain
            started = false
            mainHandler.removeCallbacks(reconnectRunnable)
            mainHandler.removeCallbacks(retryWriteRunnable)
            mainHandler.removeCallbacks(keepAliveRunnable)
            stopScan()
            closeGatt()
            lastSentSpeedCentiKph = -1
            lastConfirmedSpeedCentiKph = -1
        }
    }

    override fun send(measurement: RscMeasurement) {
        val centiKph = (measurement.metersPerSecond * 360.0).roundToInt().coerceIn(0, 4000)
        runOnMain {
            val changed = centiKph != latestSpeedCentiKph
            latestSpeedCentiKph = centiKph
            if (started && activeGatt != null && speedChar != null &&
                (changed || centiKph != lastSentSpeedCentiKph)
            ) {
                writeSpeed(centiKph)
            }
        }
    }

    private fun beginScan() {
        if (!started || scanning) return
        val adapter = bluetoothAdapter()
        val leScanner = adapter?.bluetoothLeScanner
        if (adapter == null || !adapter.isEnabled || leScanner == null) {
            emitStatus(PodStatus.BluetoothOff)
            return
        }
        scanner = leScanner
        scanning = true
        emitStatus(PodStatus.Advertising)
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(CTRL_SERVICE_UUID))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        try {
            leScanner.startScan(listOf(filter), settings, scanCallback)
            logInfo("Scanning for TreadPod M5")
        } catch (e: SecurityException) {
            scanning = false
            emitStatus(PodStatus.Unauthorized)
        } catch (e: Exception) {
            scanning = false
            emitStatus(PodStatus.Failed(e.message ?: "Scan failed"))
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
            runOnMain {
                if (!started || activeGatt != null) return@runOnMain
                stopScan()
                connect(device)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            runOnMain {
                scanning = false
                emitStatus(PodStatus.Failed("Scan error $errorCode"))
            }
        }
    }

    private fun connect(device: BluetoothDevice) {
        if (!started) return
        emitStatus(PodStatus.Starting)
        try {
            activeGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            logInfo("Connecting to M5 ${device.address}")
        } catch (e: SecurityException) {
            emitStatus(PodStatus.Unauthorized)
        } catch (e: Exception) {
            emitStatus(PodStatus.Failed(e.message ?: "Connect failed"))
        }
    }

    private fun closeGatt() {
        mainHandler.removeCallbacks(retryWriteRunnable)
        mainHandler.removeCallbacks(keepAliveRunnable)
        val gatt = activeGatt
        activeGatt = null
        speedChar = null
        statusChar = null
        pendingSpeedWriteAfterDescriptor = false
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
                    logInfo("M5 connected, discovering services")
                    try {
                        gatt.discoverServices()
                    } catch (e: SecurityException) {
                        emitStatus(PodStatus.Unauthorized)
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                    logInfo("M5 disconnected status=$status newState=$newState")
                    closeGatt()
                    lastSentSpeedCentiKph = -1
                    lastConfirmedSpeedCentiKph = -1
                    if (started) {
                        emitStatus(PodStatus.Advertising)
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
                    if (started) {
                        emitStatus(PodStatus.Advertising)
                        mainHandler.postDelayed(reconnectRunnable, RECONNECT_DELAY_MS)
                    }
                    return@runOnMain
                }
                val service = gatt.getService(CTRL_SERVICE_UUID)
                val char = service?.getCharacteristic(CTRL_SPEED_UUID)
                if (char == null) {
                    logInfo("M5 control characteristic missing")
                    closeGatt()
                    if (started) {
                        emitStatus(PodStatus.Failed("Missing M5 service"))
                    }
                    return@runOnMain
                }
                speedChar = char
                val sChar = service.getCharacteristic(CTRL_STATUS_UUID)
                statusChar = sChar

                mainHandler.removeCallbacks(keepAliveRunnable)
                mainHandler.postDelayed(keepAliveRunnable, KEEP_ALIVE_INTERVAL_MS)

                if (sChar != null) {
                    emitStatus(PodStatus.BridgeWaitingForWatch)
                    gatt.setCharacteristicNotification(sChar, true)
                    val cccd = sChar.getDescriptor(CCCD_UUID)
                    if (cccd != null) {
                        pendingSpeedWriteAfterDescriptor = true
                        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                                BluetoothStatusCodes.SUCCESS
                        } else {
                            @Suppress("DEPRECATION")
                            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                            @Suppress("DEPRECATION")
                            gatt.writeDescriptor(cccd)
                        }
                        if (!ok) {
                            pendingSpeedWriteAfterDescriptor = false
                            writeSpeed(latestSpeedCentiKph)
                        }
                        return@runOnMain
                    }
                }

                emitStatus(PodStatus.Connected)
                writeSpeed(latestSpeedCentiKph)
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            runOnMain {
                if (gatt !== activeGatt) return@runOnMain
                if (descriptor.uuid == CCCD_UUID && pendingSpeedWriteAfterDescriptor) {
                    pendingSpeedWriteAfterDescriptor = false
                    logInfo("M5 status CCCD write status=$status")
                    writeSpeed(latestSpeedCentiKph)
                    statusChar?.let { runCatching { gatt.readCharacteristic(it) } }
                }
            }
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS && characteristic.uuid == CTRL_STATUS_UUID) {
                handleStatusBytes(gatt, value)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS && characteristic.uuid == CTRL_STATUS_UUID) {
                @Suppress("DEPRECATION")
                val copy = characteristic.value?.copyOf() ?: return
                handleStatusBytes(gatt, copy)
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (characteristic.uuid == CTRL_STATUS_UUID) {
                handleStatusBytes(gatt, value)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (characteristic.uuid == CTRL_STATUS_UUID) {
                @Suppress("DEPRECATION")
                val copy = characteristic.value?.copyOf() ?: return
                handleStatusBytes(gatt, copy)
            }
        }
    }

    private fun handleStatusBytes(gatt: BluetoothGatt, bytes: ByteArray) {
        val status = parseStatus(bytes) ?: return
        runOnMain {
            if (gatt !== activeGatt) return@runOnMain
            emitStatus(if (status.watchSubscribed) PodStatus.Connected else PodStatus.BridgeWaitingForWatch)
            val previousConfirmed = lastConfirmedSpeedCentiKph
            lastConfirmedSpeedCentiKph = status.speedCentiKph

            // If we already confirmed a non-zero speed and M5 suddenly reports 0,
            // the physical emergency button on the M5NanoC6 was pressed.
            if (status.speedCentiKph == 0 && latestSpeedCentiKph > 0 && previousConfirmed == latestSpeedCentiKph) {
                logInfo("M5 reported emergency speed reset to 0")
                latestSpeedCentiKph = 0
                lastSentSpeedCentiKph = 0
                _externalSpeedResets.tryEmit(0.0)
            }
        }
    }

    private fun writeSpeed(centiKph: Int) {
        val gatt = activeGatt ?: return
        val char = speedChar ?: return
        val payload = byteArrayOf(
            (centiKph and 0xFF).toByte(),
            ((centiKph ushr 8) and 0xFF).toByte()
        )
        try {
            val initiated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(
                    char,
                    payload,
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                ) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                char.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                @Suppress("DEPRECATION")
                char.value = payload
                @Suppress("DEPRECATION")
                gatt.writeCharacteristic(char)
            }
            if (initiated) {
                lastSentSpeedCentiKph = centiKph
                mainHandler.removeCallbacks(retryWriteRunnable)
            } else {
                logInfo("Write speed rejected (busy), scheduling retry for $centiKph")
                mainHandler.removeCallbacks(retryWriteRunnable)
                mainHandler.postDelayed(retryWriteRunnable, WRITE_RETRY_DELAY_MS)
            }
        } catch (e: Exception) {
            logInfo("Write speed failed: ${e.message}")
            mainHandler.removeCallbacks(retryWriteRunnable)
            mainHandler.postDelayed(retryWriteRunnable, WRITE_RETRY_DELAY_MS)
        }
    }

    private fun bluetoothAdapter(): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun hasBleScanAndConnectPermissions(): Boolean {
        val required = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return required.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun emitStatus(status: PodStatus) {
        _statusUpdates.tryEmit(status)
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

    data class M5Status(
        val watchSubscribed: Boolean,
        val speedCentiKph: Int
    )

    companion object {
        private const val TAG = "M5PodBridge"
        private const val RECONNECT_DELAY_MS = 1_500L
        private const val WRITE_RETRY_DELAY_MS = 500L
        private const val KEEP_ALIVE_INTERVAL_MS = 3_000L
        val CTRL_SERVICE_UUID: UUID = UUID.fromString("4faf0001-1fb5-459e-8fcc-c5c9c331914b")
        val CTRL_SPEED_UUID: UUID = UUID.fromString("4faf0002-1fb5-459e-8fcc-c5c9c331914b")
        val CTRL_STATUS_UUID: UUID = UUID.fromString("4faf0003-1fb5-459e-8fcc-c5c9c331914b")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** Parses the 3-byte M5 status packet: [rscSubscribed, speedLo, speedHi]. */
        fun parseStatus(bytes: ByteArray): M5Status? {
            if (bytes.size < 3) return null
            val watchSubscribed = (bytes[0].toInt() and 0xFF) != 0
            val speedCentiKph = (bytes[1].toInt() and 0xFF) or ((bytes[2].toInt() and 0xFF) shl 8)
            return M5Status(
                watchSubscribed = watchSubscribed,
                speedCentiKph = speedCentiKph
            )
        }
    }
}
