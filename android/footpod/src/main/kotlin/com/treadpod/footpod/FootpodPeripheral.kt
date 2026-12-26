package com.treadpod.footpod

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.UUID

/**
 * Status of the phone-as-footpod peripheral. Mirrors `PodStatus` in
 * ios/TreadPod/Pod/Footpod.swift where the same states apply.
 */
sealed interface PodStatus {
    data object Starting : PodStatus
    data object BluetoothOff : PodStatus
    data object Unauthorized : PodStatus
    data object Unsupported : PodStatus
    data class Failed(val reason: String) : PodStatus
    data object Advertising : PodStatus
    data object BridgeWaitingForWatch : PodStatus
    data object Connected : PodStatus
}

/**
 * A Bluetooth running footpod the watch can pair with. Mirrors the iOS
 * `Footpod` protocol: status starts with the current value, single consumer.
 */
interface Footpod {
    val statusUpdates: SharedFlow<PodStatus>

    fun start()
    fun stop()

    /** Records the latest measurement; the peripheral notifies at 1 Hz. */
    fun send(measurement: RscMeasurement)

    /**
     * Records the latest FTMS treadmill measurement (speed/distance/incline).
     * Default no-op for footpods without an incline channel.
     */
    fun sendTreadmill(measurement: TreadmillMeasurement) = Unit
}

/** Stand-in footpod for previews and tests. Records everything sent to it. */
class MockFootpod(status: PodStatus = PodStatus.Connected) : Footpod {

    private val _statusUpdates = MutableSharedFlow<PodStatus>(
        replay = 1,
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    override val statusUpdates: SharedFlow<PodStatus> = _statusUpdates.asSharedFlow()

    var started: Boolean = false
        private set

    val sent: MutableList<RscMeasurement> = mutableListOf()
    val sentTreadmill: MutableList<TreadmillMeasurement> = mutableListOf()

    init {
        _statusUpdates.tryEmit(status)
    }

    override fun start() {
        started = true
    }

    override fun stop() {
        started = false
    }

    override fun send(measurement: RscMeasurement) {
        sent.add(measurement)
    }

    override fun sendTreadmill(measurement: TreadmillMeasurement) {
        sentTreadmill.add(measurement)
    }

    fun emit(status: PodStatus) {
        _statusUpdates.tryEmit(status)
    }
}

/**
 * Android GATT-server footpod: advertises RSC service `1814` and notifies
 * `2A53` measurements once per second while the watch is subscribed.
 *
 * This is the Android-exclusive replacement for the Raspberry Pi: the phone
 * itself becomes the footpod the COROS watch pairs with.
 */
class AndroidFootpodPeripheral(context: Context) : Footpod {

    private val appContext: Context = context.applicationContext

    private val _statusUpdates = MutableSharedFlow<PodStatus>(
        replay = 1,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    override val statusUpdates: SharedFlow<PodStatus> = _statusUpdates.asSharedFlow()

    private val bluetoothManager: BluetoothManager? =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    private var advertiser: BluetoothLeAdvertiser? = null
    private var server: BluetoothGattServer? = null
    private var measurementCharacteristic: BluetoothGattCharacteristic? = null
    private var treadmillCharacteristic: BluetoothGattCharacteristic? = null
    private var controlPointCharacteristic: BluetoothGattCharacteristic? = null
    private var pendingAdapter: BluetoothAdapter? = null
    private var serverAdapter: BluetoothAdapter? = null

    /**
     * FTMS service built but not yet handed to the GATT server. It is added
     * only after the RSC `onServiceAdded` callback: hardware log (2026-12-11)
     * showed that issuing two `addService` calls back-to-back lost both
     * callbacks entirely — no `onServiceAdded`, no advertising log, yet the
     * watch connected to a half-registered database and timed out after
     * ~30 s without ever subscribing.
     */
    private var pendingFtmsService: android.bluetooth.BluetoothGattService? = null

    /**
     * FTMS (Fitness Machine Service `1826`) is registered after RSC `1814`
     * so watches/apps that consume `2ACD` Treadmill Data receive tapped speed,
     * distance, and incline while advertising still publishes only `1814`.
     */
    private var ftmsEnabled = true

    /** True once the FTMS addService call has been issued for this server. */
    @Volatile
    private var ftmsAddInitiated = false

    /**
     * Safety net: if an `onServiceAdded` callback never arrives, start
     * advertising anyway after [FTMS_ADD_TIMEOUT_MS] instead of never
     * advertising (RSC-only if FTMS is the one missing).
     */
    private val ftmsAddTimeout = Runnable {
        if (pendingAdapter != null && running) {
            Log.w(TAG, "Service add timed out; advertising with what is registered")
            if (pendingFtmsService != null) {
                pendingFtmsService = null
                treadmillCharacteristic = null
                controlPointCharacteristic = null
            }
            startAdvertisingIfPending()
        }
    }

    /**
     * Idle-link watchdog. Hardware evidence (2026-12-11, full 45 s log): the
     * watch sometimes connects with a cached GATT database (the ACL link
     * survives our process restart and re-associates to the new server
     * within ~10 ms of open, before we advertise), then sends absolutely
     * nothing — no discovery reads, no CCCD writes, no MTU — and sits on
     * Retry even when the user taps it. If a connection stays silent this
     * long after the database is fully registered, drop it: the watch
     * reconnects through our advertisement and does a full discovery.
     * (An earlier immediate cancelConnection right after CONNECTED made
     * things worse; the delay lets a normal slow subscribe happen first.)
     */
    /** Number of consecutive idle-watchdog strikes on the current connection. */
    @Volatile
    private var idleStrikes = 0

    @SuppressLint("MissingPermission")
    private val idleConnectionWatchdog: Runnable = object : Runnable {
        override fun run() {
        val device = connectedDevice
        if (!running || device == null || watchSubscribed || treadmillSubscribed) return
        idleStrikes++
        if (idleStrikes == 1) {
            Log.w(
                TAG,
                "Watch silent for ${IDLE_CONNECTION_TIMEOUT_MS} ms after connect; " +
                    "dropping ${device.address} to force fresh discovery via advertisement"
            )
            // cancelConnection returns whether the stack accepted the drop;
            // log it — a phantom re-associated link may silently refuse.
            val accepted = try {
                server?.cancelConnection(device) ?: false
            } catch (e: Exception) {
                Log.w(TAG, "Idle cancelConnection failed: ${e.message}")
                false
            }
            Log.w(TAG, "cancelConnection accepted=$accepted")
            handler.postDelayed(this, IDLE_CONNECTION_TIMEOUT_MS)
        } else {
            // Second strike: the drop did not take (no DISCONNECTED
            // callback). Nuclear option: close and reopen the GATT server.
            // close() tears down this server's links provably; the reopen
            // re-registers the full database and finishes by advertising.
            Log.w(
                TAG,
                "Still silent after cancelConnection; restarting GATT server"
            )
            idleStrikes = 0
            stopAdvertising()
            try {
                server?.close()
            } catch (_: Exception) {
            }
            server = null
            measurementCharacteristic = null
            treadmillCharacteristic = null
            controlPointCharacteristic = null
            pendingFtmsService = null
            ftmsAddInitiated = false
            connectedDevice = null
            connectedAtElapsedMs = 0L
            watchSubscribed = false
            treadmillSubscribed = false
            controlPointSubscribed = false
            val restartAdapter = serverAdapter ?: adapter
            if (restartAdapter != null && running) {
                openServerAndAddService(restartAdapter)
            }
        }
        }
    }

    /** Starts advertising once, if a start was requested and not yet done. */
    @SuppressLint("MissingPermission")
    private fun startAdvertisingIfPending() {
        val adapter = pendingAdapter ?: return
        if (!running) return
        pendingAdapter = null
        handler.removeCallbacks(ftmsAddTimeout)
        startAdvertising(adapter)
        // NOTE (2026-12-11, second hardware round): an earlier build forcibly
        // cancelConnection()'d a device that connected before the database
        // was ready. That made things worse — the watch stayed on Retry and
        // never cleanly reconnected, whereas the pre-fix build (15:36) with
        // accepted early connections completed discovery, subscribed and
        // streamed TreadmillNotify. The watch apparently re-discovers when
        // the database changes under an existing link, or tolerates the few
        // ms registration gap. Do NOT disconnect early connections; just log.
        val earlyDevice = connectedDevice
        if (earlyDevice != null) {
            Log.i(
                TAG,
                "Watch connected before database was ready (accepted): ${earlyDevice.address}"
            )
        }
        // Arm the idle watchdog from the moment the database is ready: a
        // watch that re-associated with a cached database and then stays
        // silent gets dropped into a fresh advertisement-based reconnect.
        handler.removeCallbacks(idleConnectionWatchdog)
        handler.postDelayed(idleConnectionWatchdog, IDLE_CONNECTION_TIMEOUT_MS)
    }

    /**
     * Device from the latest connection callback. On newer Android versions
     * `BluetoothGattServer.connectedDevices` throws instead of returning the
     * list, so notifications must be addressed to this tracked device.
     */
    @Volatile
    private var connectedDevice: BluetoothDevice? = null

    @Volatile
    private var connectedAtElapsedMs: Long = 0L

    @Volatile
    private var running = false

    @Volatile
    private var advertising = false

    @Volatile
    private var watchSubscribed = false

    @Volatile
    private var treadmillSubscribed = false

    @Volatile
    private var controlPointSubscribed = false

    @Volatile
    private var latestMeasurement: RscMeasurement = RscMeasurement(0.0, 0, 0.0)

    @Volatile
    private var latestTreadmillMeasurement: TreadmillMeasurement =
        TreadmillMeasurement(0.0, 0.0, 0.0)

    private val handler = Handler(Looper.getMainLooper())

    private inline fun runOnMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            handler.post { block() }
        }
    }

    private val notifyTick = object : Runnable {
        override fun run() {
            sendMeasurementNotification()
            sendTreadmillNotification()
            if (running) handler.postDelayed(this, MEASUREMENT_INTERVAL_MS)
        }
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            runOnMain {
                if (!running) return@runOnMain
                advertising = true
                Log.i(TAG, "Advertising RSC footpod")
                emitStatus(PodStatus.Advertising)
            }
        }

        override fun onStartFailure(errorCode: Int) {
            runOnMain {
                advertising = false
                if (!running) return@runOnMain
                Log.w(TAG, "Advertising failed: $errorCode")
                emitStatus(PodStatus.Failed("Couldn't advertise footpod ($errorCode)"))
            }
        }
    }

    override fun start() {
        runOnMain {
            Log.i(TAG, "start() called")
            if (running) return@runOnMain
            val adapter = adapter
            when {
                adapter == null -> {
                    emitStatus(PodStatus.Unsupported)
                    return@runOnMain
                }
                !adapter.isEnabled -> {
                    emitStatus(PodStatus.BluetoothOff)
                    return@runOnMain
                }
                !hasAdvertisePermission() -> {
                    emitStatus(PodStatus.Unauthorized)
                    return@runOnMain
                }
                !appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) -> {
                    emitStatus(PodStatus.Unsupported)
                    return@runOnMain
                }
                else -> Unit
            }

            running = true
            emitStatus(PodStatus.Starting)

            // A previous process/activity instance may still be advertising.
            // If the watch connects to that stale advertisement before the new
            // GATT database exists, it immediately shows Retry. Stop any old
            // advertisement and close any old server first, then give the old
            // link a moment to disappear before opening the new server.
            stopAdvertising()
            try {
                server?.close()
            } catch (_: Exception) {
            }
            server = null
            measurementCharacteristic = null
            treadmillCharacteristic = null
            controlPointCharacteristic = null
            pendingFtmsService = null
            ftmsAddInitiated = false
            watchSubscribed = false
            treadmillSubscribed = false
            controlPointSubscribed = false

            val manager = bluetoothManager
            if (manager == null) {
                emitStatus(PodStatus.Unsupported)
                running = false
                return@runOnMain
            }

            // Short fixed settle, then open. Do NOT poll
            // getConnectedDevices(GATT) for emptiness: that list also contains
            // our own WatchLink *client* connection to the same watch, so it
            // never empties while the watch link is up (hardware evidence
            // 2026-12-11: 24/24 checks still listed the watch). The watch
            // tolerates connecting a few ms before registration (the 15:36
            // build streamed fine); it was the forced cancelConnection() of
            // such early connections that poisoned its Retry state.
            handler.postDelayed({
                if (!running) return@postDelayed
                openServerAndAddService(adapter)
            }, STALE_LINK_SETTLE_MS)
        }
    }

    @SuppressLint("MissingPermission")
    private fun openServerAndAddService(adapter: BluetoothAdapter) {
        val manager = bluetoothManager
        if (manager == null) {
            emitStatus(PodStatus.Unsupported)
            running = false
            return
        }

        val gattServer = try {
            manager.openGattServer(appContext, serverCallback)
        } catch (e: Exception) {
            Log.w(TAG, "openGattServer failed: ${e.message}")
            emitStatus(PodStatus.Failed("Couldn't start footpod GATT server"))
            running = false
            return
        }
        if (gattServer == null) {
            emitStatus(PodStatus.Failed("Couldn't start footpod GATT server"))
            running = false
            return
        }
        server = gattServer
        Log.i(TAG, "GATT server opened")
        try {
            val alreadyConnected = manager.getConnectedDevices(BluetoothProfile.GATT)
                .map { it.address }
            Log.i(TAG, "Already-connected devices at open: $alreadyConnected")
        } catch (e: Exception) {
            Log.w(TAG, "getConnectedDevices unavailable at open: ${e.message}")
        }

        val service = android.bluetooth.BluetoothGattService(
            RSC_SERVICE,
            android.bluetooth.BluetoothGattService.SERVICE_TYPE_PRIMARY
        )

        // The Pi reference exposes the measurement as notify-only; mirror
        // that exactly. Some watches probe characteristics strictly during
        // pairing and retry if a notify characteristic is also readable.
        val measurement = BluetoothGattCharacteristic(
            RSC_MEASUREMENT,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            0
        )
        val measurementCccd = BluetoothGattDescriptor(
            CCCD_UUID,
            BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
        )
        measurement.addDescriptor(measurementCccd)
        measurementCharacteristic = measurement
        service.addCharacteristic(measurement)

        val feature = BluetoothGattCharacteristic(
            RSC_FEATURE,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        feature.value = RSC_FEATURE_VALUE
        service.addCharacteristic(feature)

        val location = BluetoothGattCharacteristic(
            SENSOR_LOCATION,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        location.value = SENSOR_LOCATION_FOOT
        service.addCharacteristic(location)

        Log.i(
            TAG,
            "Adding service ${service.uuid} characteristics=" +
                service.characteristics.map { it.uuid }.toString()
        )
        if (!gattServer.addService(service)) {
            emitStatus(PodStatus.Failed("Couldn't add RSC service"))
            stop()
            return
        }

        // Experimental FTMS treadmill service (optional in the Pi reference):
        // carries tapped speed/distance plus incline, which RSC cannot
        // express. It is discovered in the GATT database after the watch
        // connects as a footpod; advertising still publishes only 1814,
        // mirroring the Pi, so the known-working footpod pairing is unchanged.
        val ftmsService = android.bluetooth.BluetoothGattService(
            FTMS_SERVICE,
            android.bluetooth.BluetoothGattService.SERVICE_TYPE_PRIMARY
        )

        fun readCharacteristic(uuid: UUID, value: ByteArray): BluetoothGattCharacteristic {
            val characteristic = BluetoothGattCharacteristic(
                uuid,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ
            )
            @Suppress("DEPRECATION")
            characteristic.value = value
            return characteristic
        }

        fun notifyCharacteristic(uuid: UUID): BluetoothGattCharacteristic {
            val characteristic = BluetoothGattCharacteristic(
                uuid,
                BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                0
            )
            val cccd = BluetoothGattDescriptor(
                CCCD_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
            )
            characteristic.addDescriptor(cccd)
            return characteristic
        }

        val ftmsFeature = readCharacteristic(FTMS_FEATURE, TreadmillMeasurement.FEATURE_VALUE)
        val treadmillData = notifyCharacteristic(TREADMILL_DATA)
        val supportedSpeedRange = readCharacteristic(
            SUPPORTED_SPEED_RANGE,
            TreadmillMeasurement.SUPPORTED_SPEED_RANGE_VALUE
        )
        val supportedInclinationRange = readCharacteristic(
            SUPPORTED_INCLINATION_RANGE,
            TreadmillMeasurement.SUPPORTED_INCLINATION_RANGE_VALUE
        )
        val controlPoint = BluetoothGattCharacteristic(
            FTMS_CONTROL_POINT,
            BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_INDICATE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        val controlCccd = BluetoothGattDescriptor(
            CCCD_UUID,
            BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
        )
        controlPoint.addDescriptor(controlCccd)

        treadmillCharacteristic = treadmillData
        controlPointCharacteristic = controlPoint
        ftmsService.addCharacteristic(ftmsFeature)
        ftmsService.addCharacteristic(treadmillData)
        ftmsService.addCharacteristic(supportedSpeedRange)
        ftmsService.addCharacteristic(supportedInclinationRange)
        ftmsService.addCharacteristic(controlPoint)

        Log.i(
            TAG,
            "Built service ${ftmsService.uuid} characteristics=" +
                ftmsService.characteristics.map { it.uuid }.toString() +
                " (added after RSC onServiceAdded, enabled=$ftmsEnabled)"
        )
        // Do NOT addService(FTMS) back-to-back with RSC: on the Pixel stack
        // that lost both callbacks (see pendingFtmsService). The FTMS add is
        // chained in onServiceAdded below, with ftmsAddTimeout as a net.
        // Diagnostic kill-switch: with ftmsEnabled=false the service is
        // never added and startAdvertisingIfPending() runs straight after
        // the RSC callback (no pending FTMS), restoring the RSC-only
        // database that connected reliably before FTMS.
        pendingFtmsService = if (ftmsEnabled) ftmsService else null
        if (!ftmsEnabled) {
            treadmillCharacteristic = null
            controlPointCharacteristic = null
            Log.w(TAG, "FTMS disabled (diagnostic): advertising RSC-only database")
        }
        ftmsAddInitiated = false

        // addService is asynchronous: the service is only visible to a
        // connecting watch after onServiceAdded. Advertising earlier lets
        // the watch connect to a half-registered GATT database and give up
        // with "Retry". Advertising starts from onServiceAdded below.
        // Set pendingAdapter BEFORE further async work so no callback can
        // be missed, and arm the timeout in case a callback is lost.
        pendingAdapter = adapter
        handler.removeCallbacks(ftmsAddTimeout)
        handler.postDelayed(ftmsAddTimeout, FTMS_ADD_TIMEOUT_MS)
        // Remove any existing tick chain first: watchdog server restarts call
        // this repeatedly, and each extra chain multiplies the notify rate
        // (hardware log showed ~13 packets/s instead of 1 Hz after several
        // restarts in one process, likely flooding the watch).
        handler.removeCallbacks(notifyTick)
        handler.post(notifyTick)
    }

    override fun stop() {
        runOnMain {
            running = false
            pendingAdapter = null
            serverAdapter = null
            connectedAtElapsedMs = 0L
            handler.removeCallbacksAndMessages(null)
            handler.removeCallbacks(notifyTick)
            stopAdvertising()
            try {
                server?.close()
            } catch (_: Exception) {
            }
            server = null
            measurementCharacteristic = null
            treadmillCharacteristic = null
            controlPointCharacteristic = null
            pendingFtmsService = null
            ftmsAddInitiated = false
            connectedDevice = null
            watchSubscribed = false
            treadmillSubscribed = false
            controlPointSubscribed = false
        }
    }

    override fun send(measurement: RscMeasurement) {
        latestMeasurement = measurement
    }

    override fun sendTreadmill(measurement: TreadmillMeasurement) {
        val previous = latestTreadmillMeasurement
        latestTreadmillMeasurement = measurement
        if (measurement.inclinePercent != previous.inclinePercent) {
            Log.i(
                TAG,
                "Treadmill incline changed: ${previous.inclinePercent} -> " +
                    "${measurement.inclinePercent} % (speed=${measurement.metersPerSecond} m/s)"
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertising(adapter: BluetoothAdapter) {
        serverAdapter = adapter
        val advertiser = adapter.bluetoothLeAdvertiser
        if (advertiser == null) {
            emitStatus(PodStatus.Unsupported)
            return
        }
        this.advertiser = advertiser

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()

        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .addServiceUuid(ParcelUuid(RSC_SERVICE))
            // NOTE (2026-12-11 hardware): advertising FTMS 1826 as well made
            // the Pace 4 classify the phone as a smart trainer instead of a
            // footpod, and pairing then failed with Retry. Reverted: only
            // RSC 1814 is advertised (the known-working footpod pairing);
            // FTMS is discovered in the GATT database after connecting, as
            // before. The watch does subscribe to 2ACD in that mode.
            .setIncludeTxPowerLevel(false)
            .build()
        Log.i(
            TAG,
            "Advertising: adapterName=${runCatching { adapter.name }.getOrNull()} " +
                "service=${ParcelUuid(RSC_SERVICE)}"
        )

        // The watch looks the footpod up by its 16-bit UUID, so the service
        // must be published in short form (see docs/coros-protocol.md).
        // Advertising the full 128-bit ParcelUuid of 1814 keeps that form.
        try {
            advertiser.startAdvertising(settings, data, advertiseCallback)
        } catch (e: Exception) {
            Log.w(TAG, "startAdvertising failed: ${e.message}")
            emitStatus(PodStatus.Failed("Couldn't advertise footpod"))
        }
    }

    private fun stopAdvertising() {
        // Never early-return on `advertiser == null`: after a process
        // restart our field is null while the previous instance's connectable
        // advertisement may still be live at stack level. The connection
        // callback showed the watch connecting through exactly such a stale
        // advertisement before the new database existed ("Retry").
        // Always ask the adapter's advertiser to stop.
        advertising = false
        val effectiveAdvertiser = advertiser ?: adapter?.bluetoothLeAdvertiser
        try {
            effectiveAdvertiser?.stopAdvertising(advertiseCallback)
        } catch (_: Exception) {
        }
        advertiser = null
    }

    @SuppressLint("MissingPermission")
    private fun sendMeasurementNotification() {
        if (!running || !watchSubscribed) return
        val server = server ?: return
        val characteristic = measurementCharacteristic ?: return
        val value = latestMeasurement.encoded

        val device = connectedDevice ?: run {
            Log.w(TAG, "notify skipped: no connected device tracked (subscribed=$watchSubscribed)")
            return
        }
        notifyCharacteristic(server, device, characteristic, value, confirm = false, label = "Notify")
    }

    /** Sends the FTMS treadmill measurement when the watch subscribed to `2ACD`. */
    @SuppressLint("MissingPermission")
    private fun sendTreadmillNotification() {
        if (!running || !treadmillSubscribed) return
        val server = server ?: return
        val characteristic = treadmillCharacteristic ?: return
        val value = latestTreadmillMeasurement.encoded
        val device = connectedDevice ?: run {
            Log.w(TAG, "treadmill notify skipped: no connected device tracked")
            return
        }
        notifyCharacteristic(server, device, characteristic, value, confirm = false, label = "TreadmillNotify")
    }

    /** Sends the FTMS control-point indication answering a write. */
    @SuppressLint("MissingPermission")
    private fun sendControlPointIndication(value: ByteArray) {
        val server = server ?: return
        val characteristic = controlPointCharacteristic ?: return
        val device = connectedDevice ?: return
        notifyCharacteristic(server, device, characteristic, value, confirm = true, label = "ControlIndicate")
    }

    @SuppressLint("MissingPermission")
    private fun notifyCharacteristic(
        server: BluetoothGattServer,
        device: BluetoothDevice,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
        confirm: Boolean,
        label: String
    ) {

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // notifyCharacteristicChanged(device, characteristic, value) is
            // API 33+; the device overload is required there. Mirror the Pi
            // reference (bless) by also storing the value on the
            // characteristic before notifying: some stacks/watch firmware
            // rely on the characteristic holding the current measurement.
            @Suppress("DEPRECATION")
            characteristic.value = value
            try {
                server.notifyCharacteristicChanged(device, characteristic, confirm, value)
                    .let { status ->
                        if (status == BluetoothGatt.GATT_SUCCESS) {
                            Log.i(TAG, "$label ${value.toHexString()}")
                        } else {
                            Log.w(TAG, "$label status=$status")
                        }
                    }
            } catch (e: Exception) {
                Log.w(TAG, "$label failed: ${e.message}")
            }
        } else {
            @Suppress("DEPRECATION")
            characteristic.value = value
            try {
                @Suppress("DEPRECATION")
                server.notifyCharacteristicChanged(device, characteristic, confirm)
                Log.i(TAG, "$label ${value.toHexString()}")
            } catch (e: Exception) {
                Log.w(TAG, "$label failed: ${e.message}")
            }
        }
    }

    private val serverCallback = object : BluetoothGattServerCallback() {

        override fun onServiceAdded(status: Int, service: android.bluetooth.BluetoothGattService) {
            runOnMain {
                if (!running) return@runOnMain
                Log.i(TAG, "onServiceAdded status=$status uuid=${service.uuid}")
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    if (service.uuid == FTMS_SERVICE) {
                        // FTMS is experimental and optional; RSC alone must keep
                        // working exactly as before.
                        Log.w(TAG, "FTMS add failed ($status); continuing with RSC only")
                        pendingFtmsService = null
                        treadmillCharacteristic = null
                        controlPointCharacteristic = null
                        startAdvertisingIfPending()
                    } else {
                        emitStatus(PodStatus.Failed("Couldn't add RSC service ($status)"))
                        stop()
                    }
                    return@runOnMain
                }
                when (service.uuid) {
                    RSC_SERVICE -> {
                        // Chain: only now hand FTMS to the server (see
                        // pendingFtmsService for why back-to-back adds are
                        // avoided). Advertising waits for the FTMS callback or
                        // the ftmsAddTimeout safety net.
                        val ftms = pendingFtmsService
                        val gattServer = server
                        if (ftms != null && gattServer != null && !ftmsAddInitiated) {
                            ftmsAddInitiated = true
                            Log.i(TAG, "Adding FTMS service after RSC onServiceAdded")
                            try {
                                if (!gattServer.addService(ftms)) {
                                    Log.w(TAG, "addService(FTMS) returned false; continuing RSC only")
                                    pendingFtmsService = null
                                    treadmillCharacteristic = null
                                    controlPointCharacteristic = null
                                    startAdvertisingIfPending()
                                }
                            } catch (e: Exception) {
                                Log.w(TAG, "addService(FTMS) failed: ${e.message}")
                                pendingFtmsService = null
                                treadmillCharacteristic = null
                                controlPointCharacteristic = null
                                startAdvertisingIfPending()
                            }
                        } else {
                            startAdvertisingIfPending()
                        }
                    }
                    FTMS_SERVICE -> {
                        pendingFtmsService = null
                        startAdvertisingIfPending()
                    }
                    else -> startAdvertisingIfPending()
                }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            Log.i(TAG, "MTU changed: $mtu from ${device.address}")
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            runOnMain {
                if (!running) return@runOnMain
                Log.i(
                    TAG,
                    "Connection state: status=$status newState=$newState " +
                        "bond=${device.bondState} addr=${device.address}"
                )
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    connectedDevice = device
                    idleStrikes = 0
                    connectedAtElapsedMs = SystemClock.elapsedRealtime()
                    Log.i(
                        TAG,
                        "Watch connected: ${device.address} elapsedMs=${connectedAtElapsedMs}"
                    )
                    if (pendingAdapter == null) {
                        // Normal path: database already registered (advertising
                        // was up). Arm the idle watchdog in case this central
                        // also re-associates silently with a cached database.
                        handler.removeCallbacks(idleConnectionWatchdog)
                        handler.postDelayed(idleConnectionWatchdog, IDLE_CONNECTION_TIMEOUT_MS)
                    }
                    // Match Android GATT-server samples: stop advertising while
                    // the single central is connected and restart it after a
                    // disconnect. This lifecycle was present in the hardware build
                    // that first survived the old ~30 s SMP_RSP_TIMEOUT loop after
                    // stale bonds were removed (bondState=10, 112 s connection).
                    stopAdvertising()
                    Log.i(TAG, "Advertising stopped while watch is connected")
                    emitStatus(PodStatus.Connected)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    val durationMs = if (connectedAtElapsedMs > 0L) {
                        SystemClock.elapsedRealtime() - connectedAtElapsedMs
                    } else {
                        -1L
                    }
                    Log.i(
                        TAG,
                        "Watch disconnected: ${device.address} " +
                            "connectionDurationMs=${durationMs}"
                    )
                    connectedAtElapsedMs = 0L
                    idleStrikes = 0
                    handler.removeCallbacks(idleConnectionWatchdog)
                    if (connectedDevice?.address == device.address) {
                        connectedDevice = null
                    }
                    watchSubscribed = false
                    treadmillSubscribed = false
                    controlPointSubscribed = false
                    if (running && !advertising) {
                        // Guard: advertising may already be running when we
                        // force-disconnect an early (pre-database) connection;
                        // restarting it again would fail/spam. After a normal
                        // disconnect advertising was stopped on connect, so
                        // this restarts it for the watch's auto-reconnect.
                        val adapterToRestart = serverAdapter
                        if (adapterToRestart != null) {
                            startAdvertising(adapterToRestart)
                        } else if (pendingAdapter == null) {
                            emitStatus(PodStatus.Starting)
                        }
                    }
                }
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            val valueCopy = value?.copyOf()
            runOnMain {
                val server = server ?: return@runOnMain
                Log.i(
                    TAG,
                    "Descriptor write ${descriptor.uuid} prepared=$preparedWrite " +
                        "offset=$offset value=${valueCopy?.toHexString()}"
                )
                if (descriptor.uuid == CCCD_UUID && valueCopy != null && valueCopy.isNotEmpty()) {
                    // Some Android stacks/watches expect the server to retain the
                    // written CCCD value on the descriptor itself, in addition to
                    // responding successfully.
                    if (offset == 0) {
                        @Suppress("DEPRECATION")
                        descriptor.value = valueCopy
                    }
                    when (descriptor.characteristic.uuid) {
                        RSC_MEASUREMENT -> {
                            val notificationsEnabled = valueCopy[0].toInt() and 0x01 != 0
                            watchSubscribed = notificationsEnabled
                            Log.i(TAG, "Watch subscription notifications=$notificationsEnabled")
                            if (notificationsEnabled) emitStatus(PodStatus.Connected)
                        }
                        TREADMILL_DATA -> {
                            val notificationsEnabled = valueCopy[0].toInt() and 0x01 != 0
                            treadmillSubscribed = notificationsEnabled
                            Log.i(
                                TAG,
                                "Treadmill subscription notifications=$notificationsEnabled"
                            )
                            if (notificationsEnabled) {
                                emitStatus(PodStatus.Connected)
                                sendTreadmillNotification()
                            }
                        }
                        FTMS_CONTROL_POINT -> {
                            // CCCD confirmation bit: 0x02 = indications enabled.
                            val indicationsEnabled = valueCopy[0].toInt() and 0x02 != 0
                            controlPointSubscribed = indicationsEnabled
                            Log.i(
                                TAG,
                                "Control point subscription indications=$indicationsEnabled"
                            )
                        }
                        else -> Log.i(
                            TAG,
                            "CCCD write for ${descriptor.characteristic.uuid} value=${valueCopy.toHexString()}"
                        )
                    }
                }
                if (responseNeeded) {
                    @SuppressLint("MissingPermission")
                    server.sendResponse(
                        device,
                        requestId,
                        BluetoothGatt.GATT_SUCCESS,
                        offset,
                        valueCopy
                    )
                }
            }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic
        ) {
            runOnMain {
                val server = server ?: return@runOnMain
                Log.i(TAG, "Read ${characteristic.uuid} offset=$offset")
                val value = when (characteristic.uuid) {
                    RSC_FEATURE -> RSC_FEATURE_VALUE
                    SENSOR_LOCATION -> SENSOR_LOCATION_FOOT
                    RSC_MEASUREMENT -> latestMeasurement.encoded
                    FTMS_FEATURE -> TreadmillMeasurement.FEATURE_VALUE
                    SUPPORTED_SPEED_RANGE -> TreadmillMeasurement.SUPPORTED_SPEED_RANGE_VALUE
                    SUPPORTED_INCLINATION_RANGE -> TreadmillMeasurement.SUPPORTED_INCLINATION_RANGE_VALUE
                    TREADMILL_DATA -> latestTreadmillMeasurement.encoded
                    else -> ByteArray(0)
                }
                if (offset < 0 || offset > value.size) {
                    @SuppressLint("MissingPermission")
                    server.sendResponse(
                        device,
                        requestId,
                        BluetoothGatt.GATT_INVALID_OFFSET,
                        offset,
                        null
                    )
                    return@runOnMain
                }
                val slice = if (offset == 0) value else value.copyOfRange(offset, value.size)
                @SuppressLint("MissingPermission")
                server.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            val valueCopy = value?.copyOf()
            runOnMain {
                // Fallback: some stacks deliver CCCD-like subscription writes
                // here instead of onDescriptorWriteRequest. The RSC measurement
                // characteristic itself has no writable attributes we use.
                Log.i(TAG, "Write ${characteristic.uuid} value=${valueCopy?.toHexString()}")
                val server = server ?: return@runOnMain
                if (responseNeeded) {
                    @SuppressLint("MissingPermission")
                    server.sendResponse(
                        device,
                        requestId,
                        BluetoothGatt.GATT_SUCCESS,
                        offset,
                        valueCopy
                    )
                }
                if (characteristic.uuid == FTMS_CONTROL_POINT && valueCopy != null) {
                    // Mirror the Pi FTMS control-point handling: accept
                    // request-control/reset/start/stop, answer the rest as
                    // not-supported via indication. No motor control exists.
                    val response = TreadmillMeasurement.controlPointResponse(valueCopy)
                    if (response != null) {
                        if (controlPointSubscribed) {
                            sendControlPointIndication(response)
                        } else {
                            Log.w(TAG, "Control point response not sent: indications not subscribed")
                        }
                    }
                }
            }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor
        ) {
            runOnMain {
                val server = server ?: return@runOnMain
                Log.i(TAG, "Descriptor read ${descriptor.uuid} offset=$offset")
                val value = when (descriptor.uuid) {
                    CCCD_UUID -> when (descriptor.characteristic.uuid) {
                        TREADMILL_DATA -> byteArrayOf(
                            if (treadmillSubscribed) 0x01 else 0x00,
                            0x00
                        )
                        FTMS_CONTROL_POINT -> byteArrayOf(
                            if (controlPointSubscribed) 0x02 else 0x00,
                            0x00
                        )
                        else -> byteArrayOf(
                            if (watchSubscribed) 0x01 else 0x00,
                            0x00
                        )
                    }
                    else -> ByteArray(0)
                }
                @SuppressLint("MissingPermission")
                server.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            }
        }
    }

    private fun ByteArray.toHexString(): String =
        joinToString(" ") { "%02X".format(it) }

    private fun hasAdvertisePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(appContext, android.Manifest.permission.BLUETOOTH_ADVERTISE) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun emitStatus(status: PodStatus) {
        _statusUpdates.tryEmit(status)
    }

    companion object {
        private const val TAG = "FootpodPeripheral"

        private val RSC_SERVICE: UUID = UUID.fromString("00001814-0000-1000-8000-00805F9B34FB")
        private val RSC_MEASUREMENT: UUID = UUID.fromString("00002A53-0000-1000-8000-00805F9B34FB")
        private val RSC_FEATURE: UUID = UUID.fromString("00002A54-0000-1000-8000-00805F9B34FB")
        private val SENSOR_LOCATION: UUID = UUID.fromString("00002A5D-0000-1000-8000-00805F9B34FB")
        private val FTMS_SERVICE: UUID = UUID.fromString("00001826-0000-1000-8000-00805F9B34FB")
        private val FTMS_FEATURE: UUID = UUID.fromString("00002ACC-0000-1000-8000-00805F9B34FB")
        private val TREADMILL_DATA: UUID = UUID.fromString("00002ACD-0000-1000-8000-00805F9B34FB")
        private val SUPPORTED_SPEED_RANGE: UUID = UUID.fromString("00002AD4-0000-1000-8000-00805F9B34FB")
        private val SUPPORTED_INCLINATION_RANGE: UUID = UUID.fromString("00002AD5-0000-1000-8000-00805F9B34FB")
        private val FTMS_CONTROL_POINT: UUID = UUID.fromString("00002AD9-0000-1000-8000-00805F9B34FB")
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

        private val RSC_FEATURE_VALUE = byteArrayOf(0x02, 0x00)
        private val SENSOR_LOCATION_FOOT = byteArrayOf(0x02)

        private const val MEASUREMENT_INTERVAL_MS = 1_000L
        // Short settle only (see the note at the postDelayed call site).
        private const val STALE_LINK_SETTLE_MS = 300L

        /** Max wait for an onServiceAdded callback before advertising anyway. */
        private const val FTMS_ADD_TIMEOUT_MS = 3_000L

        /**
         * How long a connected-but-completely-silent watch (no CCCD
         * subscription) is tolerated after the database is ready before we
         * drop the link to force a fresh advertisement-based discovery.
         * Normal subscription takes ~1–2 s after connect.
         */
        private const val IDLE_CONNECTION_TIMEOUT_MS = 5_000L

    }
}
