package com.treadpod.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.treadpod.app.MainActivity
import com.treadpod.app.run.AppGraph
import com.treadpod.domain.run.RunSessionCoordinator
import com.treadpod.domain.run.RunSessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Owns the active phone footpod and 1 Hz ticker while the UI is backgrounded.
 */
class RunService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var coordinator: RunSessionCoordinator? = null
    private var tickerJob: Job? = null
    private var stateJob: Job? = null
    private var settingsJob: Job? = null
    private var hrJob: Job? = null
    private var m5ResetJob: Job? = null
    private lateinit var bubble: HrBubbleOverlay

    @Volatile
    private var floatingBubbleEnabled = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        bubble = HrBubbleOverlay(applicationContext)
        createNotificationChannel()
        startForegroundWithNotification()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        ensureCoordinator()
        startForegroundWithNotification()
        return START_STICKY
    }

    private fun ensureCoordinator() {
        if (coordinator != null) return
        val created = AppGraph.coordinator(applicationContext)
        coordinator = created
        val footpod = AppGraph.switchableFootpod(applicationContext)
        val m5Bridge = AppGraph.m5PodBridge(applicationContext)
        val hrStrap = AppGraph.hrStrapClient(applicationContext)
        val settingsStore = AppGraph.settingsStore(applicationContext)

        settingsJob = scope.launch {
            val initial = settingsStore.settings.first()
            footpod.setMode(initial.podMode)
            created.setMaxHeartRate(initial.maxHeartRateBpm)
            hrStrap.setTargetAddress(initial.hrStrapAddress)
            floatingBubbleEnabled = initial.floatingBubbleEnabled
            if (initial.hrStrapEnabled) {
                hrStrap.start()
            } else {
                hrStrap.stop()
            }
            created.start()

            settingsStore.settings.collect { settings ->
                footpod.setMode(settings.podMode)
                created.setMaxHeartRate(settings.maxHeartRateBpm)
                hrStrap.setTargetAddress(settings.hrStrapAddress)
                floatingBubbleEnabled = settings.floatingBubbleEnabled
                refreshBubble(created.state.value)
                if (settings.hrStrapEnabled) {
                    hrStrap.start()
                } else {
                    hrStrap.stop()
                }
            }
        }

        tickerJob = scope.launch {
            while (isActive) {
                delay(TICK_INTERVAL_MS)
                created.tick()
            }
        }
        stateJob = scope.launch {
            created.state.collect { state ->
                updateNotification(state)
                refreshBubble(state)
            }
        }
        hrJob = scope.launch {
            hrStrap.heartRateBpm.collect { bpm ->
                created.updateHeartRate(bpm)
            }
        }
        m5ResetJob = scope.launch {
            m5Bridge.externalSpeedResets.collect { speedKph ->
                created.setSpeed(speedKph)
            }
        }
    }

    override fun onDestroy() {
        if (::bubble.isInitialized) bubble.hide()
        tickerJob?.cancel()
        stateJob?.cancel()
        settingsJob?.cancel()
        hrJob?.cancel()
        m5ResetJob?.cancel()
        AppGraph.hrStrapClient(applicationContext).stop()
        coordinator?.stop()
        coordinator = null
        scope.cancel()
        super.onDestroy()
    }

    private fun startForegroundWithNotification() {
        val notification = buildNotification(coordinator?.state?.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    /**
     * Shows the floating HR bubble over other apps while a run is active.
     * Silently hidden when disabled, during READY, or without the overlay
     * permission (which must be granted manually in system settings).
     */
    private fun refreshBubble(state: RunSessionState?) {
        if (!floatingBubbleEnabled || state == null ||
            state.phase == RunSessionState.Phase.READY ||
            !Settings.canDrawOverlays(this)
        ) {
            bubble.hide()
            return
        }
        bubble.show()
        bubble.update(state)
    }

    private fun updateNotification(state: RunSessionState) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(state))
    }

    private fun buildNotification(state: RunSessionState?): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = when (state?.phase) {
            RunSessionState.Phase.RECORDING -> "TreadPod running"
            RunSessionState.Phase.PAUSED -> "TreadPod paused"
            else -> "TreadPod ready"
        }
        val text = buildString {
            val speed = state?.speedKph ?: 0.0
            append(String.format(Locale.US, "%.1f km/h", speed))
            val distance = state?.distanceMeters ?: 0.0
            if (distance > 0) append(String.format(Locale.US, " · %.2f km", distance / 1000.0))
            val bpm = state?.latestHrBpm
            if (bpm != null) append(" · $bpm bpm")
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            // Elapsed-timer chronometer in the expanded/lock-screen notification;
            // anchored to moving time so pauses don't count. System-driven, no
            // per-second re-posts needed for the timer itself.
            .setWhen(
                System.currentTimeMillis() -
                    ((state?.movingSeconds ?: 0.0) * 1000).toLong()
            )
            .setUsesChronometer(state?.phase == RunSessionState.Phase.RECORDING)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(
                NotificationCompat.Action(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    "Stop",
                    stopPendingIntent()
                )
            )
            .build()
    }

    private fun stopPendingIntent(): PendingIntent =
        PendingIntent.getService(
            this,
            1,
            stopIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Footpod & treadmill controller",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps the BLE footpod / FTMS service running in the background"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val ACTION_START = "com.treadpod.app.action.START_RUN"
        const val ACTION_STOP = "com.treadpod.app.action.STOP_RUN_SERVICE"

        private const val CHANNEL_ID = "run_tracking"
        private const val NOTIFICATION_ID = 1001
        private const val TICK_INTERVAL_MS = 1_000L

        fun startIntent(context: Context): Intent =
            Intent(context, RunService::class.java).setAction(ACTION_START)

        fun stopIntent(context: Context): Intent =
            Intent(context, RunService::class.java).setAction(ACTION_STOP)
    }
}
