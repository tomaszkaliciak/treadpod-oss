package com.treadpod.app.run

import android.content.Context
import com.treadpod.domain.run.RunSessionCoordinator
import com.treadpod.footpod.AndroidFootpodPeripheral
import com.treadpod.footpod.HrStrapClient
import com.treadpod.footpod.M5PodBridge
import com.treadpod.footpod.SwitchableFootpod
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Manual composition root. Holds process-wide singletons so the activity
 * and foreground service share the same settings store and coordinator.
 */
object AppGraph {

    @Volatile
    private var settingsInstance: SettingsStore? = null

    @Volatile
    private var footpodInstance: SwitchableFootpod? = null

    @Volatile
    private var m5BridgeInstance: M5PodBridge? = null

    @Volatile
    private var hrStrapInstance: HrStrapClient? = null

    @Volatile
    private var coordinatorInstance: RunSessionCoordinator? = null

    /** Process-wide scope for singleton coordinator and fire-and-forget persistence. */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun settingsStore(context: Context): SettingsStore {
        settingsInstance?.let { return it }
        synchronized(this) {
            settingsInstance?.let { return it }
            return SettingsStore(context.applicationContext).also { settingsInstance = it }
        }
    }

    fun m5PodBridge(context: Context): M5PodBridge {
        m5BridgeInstance?.let { return it }
        synchronized(this) {
            m5BridgeInstance?.let { return it }
            return M5PodBridge(context.applicationContext).also { m5BridgeInstance = it }
        }
    }

    fun switchableFootpod(context: Context): SwitchableFootpod {
        footpodInstance?.let { return it }
        synchronized(this) {
            footpodInstance?.let { return it }
            val appContext = context.applicationContext
            return SwitchableFootpod(
                phoneFootpod = AndroidFootpodPeripheral(appContext),
                m5Footpod = m5PodBridge(appContext),
                scope = appScope
            ).also { footpodInstance = it }
        }
    }

    fun hrStrapClient(context: Context): HrStrapClient {
        hrStrapInstance?.let { return it }
        synchronized(this) {
            hrStrapInstance?.let { return it }
            return HrStrapClient(context.applicationContext).also { hrStrapInstance = it }
        }
    }

    fun coordinator(context: Context): RunSessionCoordinator {
        coordinatorInstance?.let { return it }
        synchronized(this) {
            coordinatorInstance?.let { return it }
            val appContext = context.applicationContext
            val coordinator = RunSessionCoordinator(
                footpod = switchableFootpod(appContext),
                scope = appScope
            )
            return coordinator.also { coordinatorInstance = it }
        }
    }
}
