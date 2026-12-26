package com.treadpod.footpod

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/** Transport mode for delivering speed to the watch. */
enum class PodMode {
    PHONE,
    M5_BRIDGE
}

/**
 * Delegates [Footpod] calls to either the on-phone BLE peripheral or the
 * [M5PodBridge] client, allowing runtime switching without recreating the
 * session coordinator.
 */
class SwitchableFootpod(
    private val phoneFootpod: Footpod,
    private val m5Footpod: Footpod,
    private val scope: CoroutineScope
) : Footpod {

    private val _statusUpdates = MutableSharedFlow<PodStatus>(
        replay = 1,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    ).apply { tryEmit(PodStatus.Starting) }

    override val statusUpdates: SharedFlow<PodStatus> = _statusUpdates.asSharedFlow()

    private var mode: PodMode = PodMode.PHONE
    private var started = false
    private var statusJob: Job? = null
    private var lastMeasurement: RscMeasurement? = null
    private var lastTreadmillMeasurement: TreadmillMeasurement? = null

    private val activeFootpod: Footpod
        get() = when (mode) {
            PodMode.PHONE -> phoneFootpod
            PodMode.M5_BRIDGE -> m5Footpod
        }

    fun setMode(newMode: PodMode) {
        if (newMode == mode) return
        val wasStarted = started
        if (wasStarted) {
            activeFootpod.stop()
        }
        mode = newMode
        if (wasStarted) {
            subscribeStatus()
            activeFootpod.start()
            lastMeasurement?.let { activeFootpod.send(it) }
            lastTreadmillMeasurement?.let { activeFootpod.sendTreadmill(it) }
        }
    }

    override fun start() {
        if (started) return
        started = true
        subscribeStatus()
        activeFootpod.start()
    }

    override fun stop() {
        if (!started) return
        started = false
        statusJob?.cancel()
        statusJob = null
        activeFootpod.stop()
    }

    override fun send(measurement: RscMeasurement) {
        lastMeasurement = measurement
        activeFootpod.send(measurement)
    }

    override fun sendTreadmill(measurement: TreadmillMeasurement) {
        lastTreadmillMeasurement = measurement
        activeFootpod.sendTreadmill(measurement)
    }

    private fun subscribeStatus() {
        statusJob?.cancel()
        val target = activeFootpod
        statusJob = scope.launch {
            target.statusUpdates.collect { status ->
                _statusUpdates.tryEmit(status)
            }
        }
    }
}
