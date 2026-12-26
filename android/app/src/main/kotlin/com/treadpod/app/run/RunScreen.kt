package com.treadpod.app.run

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.treadpod.domain.run.HrSample
import com.treadpod.domain.run.IntervalPlan
import com.treadpod.domain.run.IntervalProgress
import com.treadpod.domain.run.RunSessionCoordinator
import com.treadpod.domain.run.RunSessionState
import com.treadpod.footpod.HrStrapStatus
import com.treadpod.footpod.PodMode
import com.treadpod.footpod.PodStatus
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Treadmill speed controller screen. Tapping speed updates the footpod
 * (phone BLE or M5NanoC6 bridge) immediately; optional timer, laps,
 * intervals, and BLE HR strap telemetry run alongside.
 */
@Composable
fun RunScreen(
    coordinator: RunSessionCoordinator,
    settings: RunSettings,
    onOpenIntervals: () -> Unit,
    onOpenSettings: () -> Unit,
    onStartService: () -> Unit,
    onExitApp: () -> Unit = {}
) {
    val context = LocalContext.current
    val view = LocalView.current
    val haptics = LocalHapticFeedback.current
    val state by coordinator.state.collectAsState()
    val hrClient = remember(context) { AppGraph.hrStrapClient(context) }
    val settingsStore = remember(context) { AppGraph.settingsStore(context) }
    val scope = rememberCoroutineScope()
    val hrBpm by hrClient.heartRateBpm.collectAsState()
    val hrStatus by hrClient.status.collectAsState()
    var permissionsGranted by remember { mutableStateOf(hasBluetoothPermissions(context)) }
    var confirmReset by remember { mutableStateOf(false) }
    var confirmExit by remember { mutableStateOf(false) }

    DisposableEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        permissionsGranted = hasBluetoothPermissions(context)
    }

    LaunchedEffect(permissionsGranted) {
        if (permissionsGranted) onStartService()
    }

    val announcement = state.intervalAnnouncement
    LaunchedEffect(announcement?.id) {
        if (announcement != null) vibrateShort(context)
    }

    LaunchedEffect(state.intervalCountdown) {
        if (state.intervalCountdown > 0 && state.intervalsActive) {
            vibrateShort(context, durationMs = 55L)
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset session?") },
            text = { Text("This clears the current timer, distance, laps, and active intervals.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmReset = false
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        coordinator.stopRun()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = Color.White
                    )
                ) { Text("Reset") }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text("Cancel") }
            }
        )
    }

    if (confirmExit) {
        AlertDialog(
            onDismissRequest = { confirmExit = false },
            title = { Text("Stop & exit TreadPod?") },
            text = { Text("This stops the background BLE footpod service and ends the current session.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmExit = false
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onExitApp()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = Color.White
                    )
                ) { Text("Exit") }
            },
            dismissButton = {
                TextButton(onClick = { confirmExit = false }) { Text("Cancel") }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        TopUtilityBar(
            podState = state.podState,
            podMode = settings.podMode,
            onOpenIntervals = onOpenIntervals,
            onOpenSettings = onOpenSettings,
            onExit = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                if (state.movingSeconds > 0 || state.intervalsActive) {
                    confirmExit = true
                } else {
                    onExitApp()
                }
            }
        )

        if (!permissionsGranted) {
            PermissionBanner(
                onGrant = { permissionLauncher.launch(requestablePermissions().toTypedArray()) }
            )
        }

        HeroSpeedSection(
            state = state,
            settings = settings,
            hrBpm = hrBpm,
            hrStatus = hrStatus,
            onRequestReset = {
                if (state.movingSeconds > 0 || state.intervalsActive) {
                    confirmReset = true
                } else {
                    coordinator.stopRun()
                }
            }
        )

        if (settings.hrStrapEnabled) {
            val lapStartSeconds = remember(state.laps) { hrLapStartSeconds(state.laps) }
            HeartRateSection(
                currentBpm = hrBpm,
                hrMax = settings.maxHeartRateBpm,
                zoneSeconds = state.zoneSeconds,
                hrSamples = state.hrSamples,
                lapStartSeconds = lapStartSeconds,
                movingSeconds = state.movingSeconds,
                chartMode = settings.hrChartMode,
                chartWindowMinutes = settings.hrChartWindowMinutes,
                isPaused = state.phase == RunSessionState.Phase.PAUSED,
                onChartModeChange = { mode ->
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    scope.launch { settingsStore.save(settings.copy(hrChartMode = mode)) }
                }
            )
        }

        if (state.intervalsActive) {
            IntervalBanner(
                remaining = state.intervalRemaining,
                currentSegment = state.currentIntervalSegment,
                nextSegment = state.nextIntervalSegment,
                totalReps = state.intervalTotalReps,
                announcementText = state.intervalAnnouncement?.text,
                onEnd = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    coordinator.endIntervals()
                }
            )
        }

        TransportControls(
            state = state,
            settings = settings,
            coordinator = coordinator,
            onTapHaptic = { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
            onRequestReset = { confirmReset = true }
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

        SpeedControlsSection(
            speedKph = state.speedKph,
            settings = settings,
            onStep = { delta ->
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                coordinator.adjustSpeed(delta)
            },
            onSelect = { value ->
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                coordinator.setSpeed(value)
            }
        )

        if (settings.podMode == PodMode.PHONE) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            InclineControlsSection(
                inclinePercent = state.inclinePercent,
                onStep = { delta ->
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    coordinator.adjustIncline(delta)
                },
                onSelect = { value ->
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    coordinator.setIncline(value)
                }
            )
        }

        if (state.laps.size > 1 || state.currentLap.movingSeconds > 0) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            LapsSection(state)
        }
    }
}

@Composable
private fun TopUtilityBar(
    podState: PodStatus?,
    podMode: PodMode,
    onOpenIntervals: () -> Unit,
    onOpenSettings: () -> Unit,
    onExit: () -> Unit
) {
    val (dotColor, statusText) = podStatusPresentation(podState, podMode)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = onOpenIntervals,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text("Intervals", color = MaterialTheme.colorScheme.onSurface, maxLines = 1, softWrap = false)
            }
            TextButton(
                onClick = onOpenSettings,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text("Settings", color = MaterialTheme.colorScheme.onSurface, maxLines = 1, softWrap = false)
            }
            Box(
                modifier = Modifier
                    .padding(horizontal = 2.dp)
                    .width(1.dp)
                    .height(16.dp)
                    .background(MaterialTheme.colorScheme.outline)
            )
            TextButton(
                onClick = onExit,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text("Exit", color = MaterialTheme.colorScheme.error, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun PermissionBanner(onGrant: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "Bluetooth permission needed",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                "Allow Nearby devices so TreadPod can connect to your watch, M5NanoC6, or BLE HR strap.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = onGrant, shape = RoundedCornerShape(8.dp)) {
                Text("Grant permissions")
            }
        }
    }
}

@Composable
private fun HeroSpeedSection(
    state: RunSessionState,
    settings: RunSettings,
    hrBpm: Int?,
    hrStatus: HrStrapStatus,
    onRequestReset: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val (phaseText, phaseColor) = when (state.phase) {
                RunSessionState.Phase.READY -> "READY" to MaterialTheme.colorScheme.onSurfaceVariant
                RunSessionState.Phase.RECORDING -> "RECORDING" to MaterialTheme.colorScheme.primary
                RunSessionState.Phase.PAUSED -> "PAUSED" to TreadPodColors.StatusWarning
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = phaseText,
                    style = MaterialTheme.typography.labelMedium,
                    letterSpacing = 1.2.sp,
                    fontWeight = FontWeight.Bold,
                    color = phaseColor
                )
                if (state.isResting) {
                    Text(
                        text = "REST",
                        style = MaterialTheme.typography.labelMedium,
                        letterSpacing = 1.2.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }
            if (state.phase != RunSessionState.Phase.READY || state.movingSeconds > 0 || state.intervalsActive) {
                TextButton(
                    onClick = onRequestReset,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Text("Reset", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = Format.speedKph(state.speedKph),
                    style = MaterialTheme.typography.displayLarge.tabular,
                    fontSize = 68.sp,
                    lineHeight = 68.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(modifier = Modifier.width(6.dp))
                Column(modifier = Modifier.padding(bottom = 10.dp)) {
                    Text(
                        text = "km/h",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = Format.pace(state.secondsPerKm),
                        style = MaterialTheme.typography.titleMedium.tabular,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            if (settings.hrStrapEnabled) {
                val activeZone = hrBpm?.let { RunSessionCoordinator.zoneIndexFor(it, settings.maxHeartRateBpm) }
                Column(
                    horizontalAlignment = Alignment.End,
                    modifier = Modifier.padding(bottom = 10.dp)
                ) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        if (activeZone != null) {
                            Box(
                                modifier = Modifier
                                    .padding(end = 6.dp, bottom = 4.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(zoneColor(activeZone))
                                    .padding(horizontal = 7.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = "Z${activeZone + 1}",
                                    style = MaterialTheme.typography.labelMedium.tabular,
                                    fontWeight = FontWeight.Bold,
                                    color = if (activeZone == 4) Color.White else Color.Black
                                )
                            }
                        }
                        Text(
                            text = hrBpm?.toString() ?: "--",
                            style = MaterialTheme.typography.headlineLarge.tabular,
                            fontWeight = FontWeight.Bold,
                            color = TreadPodColors.HeartRate
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "BPM",
                            modifier = Modifier.padding(bottom = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = TreadPodColors.HeartRate
                        )
                    }
                    val strapLabel = when (hrStatus) {
                        is HrStrapStatus.Connected -> hrStatus.name
                        HrStrapStatus.Connecting -> "Connecting…"
                        HrStrapStatus.Scanning -> "Searching HR…"
                        HrStrapStatus.NotSelected -> "Select in Settings"
                        HrStrapStatus.Disconnected -> "HR off"
                    }
                    Text(
                        text = strapLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (state.phase != RunSessionState.Phase.READY || state.movingSeconds > 0) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Stat("TIME", Format.duration(state.movingSeconds))
                Stat("DIST", Format.distanceKm(state.distanceMeters))
                Stat("LAP ${state.currentLap.number}", Format.duration(state.currentLap.movingSeconds))
                if (state.avgHrBpm != null) {
                    Stat("AVG HR", "${state.avgHrBpm}")
                }
            }
        }
    }
}

@Composable
private fun HeartRateSection(
    currentBpm: Int?,
    hrMax: Int,
    zoneSeconds: List<Double>,
    hrSamples: List<HrSample>,
    lapStartSeconds: List<Double>,
    movingSeconds: Double,
    chartMode: HrChartMode,
    chartWindowMinutes: Int,
    isPaused: Boolean,
    onChartModeChange: (HrChartMode) -> Unit
) {
    val activeZone = currentBpm?.let { RunSessionCoordinator.zoneIndexFor(it, hrMax) }
    val totalZoneSeconds = zoneSeconds.sum().coerceAtLeast(1.0)
    val bounds = listOf(
        0 to (hrMax * 0.60).roundToInt(),
        (hrMax * 0.60).roundToInt() to (hrMax * 0.70).roundToInt(),
        (hrMax * 0.70).roundToInt() to (hrMax * 0.80).roundToInt(),
        (hrMax * 0.80).roundToInt() to (hrMax * 0.90).roundToInt(),
        (hrMax * 0.90).roundToInt() to hrMax
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Header and chart-mode switch share one row to keep the card compact
        // enough that the transport controls stay reachable without scrolling.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "HR ZONES · TREND",
                    style = MaterialTheme.typography.labelSmall,
                    letterSpacing = 1.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (chartMode == HrChartMode.WINDOW) {
                        "MAX $hrMax bpm · LAST $chartWindowMinutes MIN"
                    } else {
                        "MAX $hrMax bpm · FULL RUN"
                    },
                    style = MaterialTheme.typography.labelSmall.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ChartModeChip(
                    label = "Full",
                    selected = chartMode == HrChartMode.FULL,
                    onClick = { onChartModeChange(HrChartMode.FULL) }
                )
                ChartModeChip(
                    label = "$chartWindowMinutes min",
                    selected = chartMode == HrChartMode.WINDOW,
                    onClick = { onChartModeChange(HrChartMode.WINDOW) }
                )
            }
        }

        // Taller while paused for review; compact while recording so the
        // transport controls remain close to the thumb.
        val chartHeight by animateDpAsState(
            targetValue = if (isPaused) HR_CHART_HEIGHT_PAUSED else HR_CHART_HEIGHT,
            animationSpec = tween(durationMillis = 250),
            label = "hrChartHeight"
        )
        HeartRateTrendChart(
            samples = hrSamples,
            hrMax = hrMax,
            movingSeconds = movingSeconds,
            currentBpm = currentBpm,
            mode = chartMode,
            windowMinutes = chartWindowMinutes,
            lapStartSeconds = lapStartSeconds,
            chartHeight = chartHeight
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        for (i in 0..4) {
            val sec = zoneSeconds.getOrElse(i) { 0.0 }
            val frac = (sec / totalZoneSeconds).toFloat().coerceIn(0f, 1f)
            val isCurrent = activeZone == i
            val color = zoneColor(i)
            val (low, high) = bounds[i]
            val rangeLabel = if (i == 4) "$low+" else "$low–$high"

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Z${i + 1}",
                    modifier = Modifier.width(24.dp),
                    style = MaterialTheme.typography.labelMedium.tabular,
                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                    color = if (isCurrent) color else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = rangeLabel,
                    modifier = Modifier.width(56.dp),
                    style = MaterialTheme.typography.labelSmall.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    if (frac > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(frac)
                                .clip(RoundedCornerShape(3.dp))
                                .background(color)
                        )
                    }
                }
                Text(
                    text = Format.duration(sec),
                    modifier = Modifier.width(44.dp),
                    style = MaterialTheme.typography.labelSmall.tabular,
                    color = if (isCurrent) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        }
    }
}

@Composable
private fun ChartModeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.surfaceVariant
            )
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.tabular,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.onPrimary
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * HR trend over moving time, drawn on canvas. Horizontal scope (full session
 * vs sliding window) and the vertical domain are computed by [hrChartView]:
 * the domain adapts to the zones visible in the current scope, so a steady
 * Z2/Z3 effort shows the Z2–Z3 boundary prominently instead of the full
 * Z1–Z5 range. Zone bands (same colors as the bars below) sit behind the line;
 * gaps longer than [HR_CHART_GAP_SECONDS] (strap dropouts — pauses don't
 * create one, since the x-axis is moving time) break the line rather than
 * interpolating across them.
 */
@Composable
private fun HeartRateTrendChart(
    samples: List<HrSample>,
    hrMax: Int,
    movingSeconds: Double,
    currentBpm: Int?,
    mode: HrChartMode,
    windowMinutes: Int,
    lapStartSeconds: List<Double>,
    chartHeight: Dp = HR_CHART_HEIGHT
) {
    val surfaceColor = MaterialTheme.colorScheme.surface
    val outlineColor = MaterialTheme.colorScheme.outline
    val axisColor = MaterialTheme.colorScheme.onSurfaceVariant
    val view = hrChartView(
        samples = samples,
        movingSeconds = movingSeconds,
        currentBpm = currentBpm,
        hrMax = hrMax,
        mode = mode,
        windowMinutes = windowMinutes
    )
    val visibleSamples = view.visibleSamples
    val rangeText = if (view.minBpm != null) "${view.minBpm}–${view.maxBpm} bpm" else null

    // Label geometry shared by the canvas plot and the side gutters: the plot
    // is inset 6 dp top/bottom, labels sit in fixed columns beside the canvas
    // (normal layout flow) so they cannot be hidden behind it.
    val plotTopDp = 6.dp
    val plotHeightDp = chartHeight - plotTopDp * 2
    val leftGutterWidth = 30.dp
    val rightGutterWidth = 24.dp
    val domainSpan = (view.domainMaxBpm - view.domainMinBpm).coerceAtLeast(1f)
    fun fracFor(bpm: Float): Float =
        ((bpm - view.domainMinBpm) / domainSpan).coerceIn(0f, 1f)

    val zoneLowerFractions = listOf(0.40f, 0.60f, 0.70f, 0.80f, 0.90f)
    val boundariesInDomain = listOf(0.60f, 0.70f, 0.80f, 0.90f)
        .map { it * hrMax }
        .filter { it > view.domainMinBpm && it < view.domainMaxBpm }
    val boundaryLabelYs = boundariesInDomain.map { bpm ->
        plotTopDp + plotHeightDp * (1f - fracFor(bpm))
    }

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(chartHeight)
        ) {
            // Left Y gutter: bpm value at every in-domain zone boundary, plus
            // the domain ends when they are not colliding with a boundary.
            // Each label gets a short tick at the gutter's right edge so the
            // value reads as belonging to the gridline at the plot's left edge.
            Box(
                modifier = Modifier
                    .width(leftGutterWidth)
                    .fillMaxHeight()
            ) {
                val showMaxLabel = boundaryLabelYs.none { it - plotTopDp < 16.dp }
                val showMinLabel = boundaryLabelYs.none { plotTopDp + plotHeightDp - it < 16.dp }
                if (showMaxLabel) {
                    Text(
                        text = view.domainMaxBpm.roundToInt().toString(),
                        modifier = Modifier.align(Alignment.TopStart),
                        style = MaterialTheme.typography.labelSmall.tabular,
                        color = axisColor
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = plotTopDp - 0.5.dp)
                            .width(6.dp)
                            .height(1.dp)
                            .background(axisColor.copy(alpha = 0.55f))
                    )
                }
                boundariesInDomain.forEach { boundaryBpm ->
                    val y = plotTopDp + plotHeightDp * (1f - fracFor(boundaryBpm))
                    Text(
                        text = boundaryBpm.roundToInt().toString(),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(top = y - 7.dp),
                        style = MaterialTheme.typography.labelSmall.tabular,
                        color = axisColor
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = y - 0.5.dp)
                            .width(6.dp)
                            .height(1.dp)
                            .background(axisColor.copy(alpha = 0.55f))
                    )
                }
                if (showMinLabel) {
                    Text(
                        text = view.domainMinBpm.roundToInt().toString(),
                        modifier = Modifier.align(Alignment.BottomStart),
                        style = MaterialTheme.typography.labelSmall.tabular,
                        color = axisColor
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = plotTopDp + plotHeightDp - 0.5.dp)
                            .width(6.dp)
                            .height(1.dp)
                            .background(axisColor.copy(alpha = 0.55f))
                    )
                }
            }

            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                .semantics {
                    contentDescription = if (visibleSamples.isEmpty()) {
                        "Heart rate trend, no data yet"
                    } else {
                        "Heart rate trend, ${visibleSamples.last().bpm} bpm, range $rangeText"
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val plotTop = 6.dp.toPx()
                val plotBottom = size.height - 6.dp.toPx()
                val plotHeight = (plotBottom - plotTop).coerceAtLeast(1f)

                fun yFor(bpm: Float): Float {
                    val span = (view.domainMaxBpm - view.domainMinBpm).coerceAtLeast(1f)
                    val frac = ((bpm - view.domainMinBpm) / span).coerceIn(0f, 1f)
                    return plotBottom - frac * plotHeight
                }

                // Only the zones overlapped by the adaptive domain are drawn,
                // clipped to it, so unused zones (e.g. Z1/Z5 on a steady Z2/Z3
                // run) do not eat vertical space.
                val zoneLowerFractions = listOf(0.40f, 0.60f, 0.70f, 0.80f, 0.90f)
                for (zone in view.visibleZones) {
                    val lowerBpm = maxOf(zoneLowerFractions[zone] * hrMax, view.domainMinBpm)
                    val upperBpm = minOf(
                        (if (zone < 4) zoneLowerFractions[zone + 1] else 1.00f) * hrMax,
                        view.domainMaxBpm
                    )
                    val bandTop = yFor(upperBpm)
                    val bandBottom = yFor(lowerBpm)
                    if (bandBottom > bandTop) {
                        drawRect(
                            color = zoneColor(zone).copy(alpha = HR_CHART_BAND_ALPHA),
                            topLeft = Offset(0f, bandTop),
                            size = Size(size.width, bandBottom - bandTop)
                        )
                    }
                }
                for (edge in listOf(0.60f, 0.70f, 0.80f, 0.90f)) {
                    val boundaryBpm = edge * hrMax
                    if (boundaryBpm > view.domainMinBpm && boundaryBpm < view.domainMaxBpm) {
                        val y = yFor(boundaryBpm)
                        drawLine(
                            color = outlineColor.copy(alpha = 0.35f),
                            start = Offset(0f, y),
                            end = Offset(size.width, y),
                            strokeWidth = 1f
                        )
                    }
                }

                // Lap markers: dashed verticals at each lap start inside the
                // visible range, so HR response can be read per lap.
                for (lapStart in lapStartSeconds) {
                    if (lapStart > view.startSeconds && lapStart < view.endSeconds) {
                        val x = (((lapStart - view.startSeconds) / view.durationSeconds).toFloat())
                            .coerceIn(0f, 1f) * size.width
                        drawLine(
                            color = axisColor.copy(alpha = 0.85f),
                            start = Offset(x, plotTop),
                            end = Offset(x, plotBottom),
                            strokeWidth = 1.5.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f))
                        )
                    }
                }

                if (visibleSamples.isNotEmpty()) {
                    fun xFor(seconds: Double): Float =
                        (((seconds - view.startSeconds) / view.durationSeconds).toFloat())
                            .coerceIn(0f, 1f) * size.width

                    // Keep the path cheap on long runs; the last sample always draws.
                    val display = if (visibleSamples.size <= HR_CHART_MAX_POINTS) {
                        visibleSamples
                    } else {
                        val stride = ceil(visibleSamples.size / HR_CHART_MAX_POINTS.toDouble()).toInt()
                        visibleSamples.filterIndexed { index, _ -> index % stride == 0 }
                            .let { kept ->
                                if (kept.last() != visibleSamples.last()) kept + visibleSamples.last() else kept
                            }
                    }

                    // Split into contiguous segments at dropout gaps, then smooth
                    // each with midpoint quadratics.
                    val segments = mutableListOf<MutableList<Offset>>()
                    var previousSample: HrSample? = null
                    for (sample in display) {
                        if (previousSample == null ||
                            sample.movingSeconds - previousSample.movingSeconds > HR_CHART_GAP_SECONDS
                        ) {
                            segments.add(mutableListOf())
                        }
                        segments.last().add(Offset(xFor(sample.movingSeconds), yFor(sample.bpm.toFloat())))
                        previousSample = sample
                    }

                    fun smoothPath(points: List<Offset>, area: Boolean): Path {
                        val path = Path()
                        if (area) {
                            path.moveTo(points.first().x, plotBottom)
                        } else {
                            path.moveTo(points.first().x, points.first().y)
                        }
                        if (points.size == 2) {
                            path.lineTo(points[1].x, points[1].y)
                        } else {
                            for (i in 1 until points.lastIndex) {
                                val midX = (points[i].x + points[i + 1].x) / 2f
                                val midY = (points[i].y + points[i + 1].y) / 2f
                                path.quadraticBezierTo(points[i].x, points[i].y, midX, midY)
                            }
                            path.lineTo(points.last().x, points.last().y)
                        }
                        if (area) {
                            path.lineTo(points.last().x, plotBottom)
                            path.close()
                        }
                        return path
                    }

                    for (segment in segments) {
                        if (segment.size == 1) {
                            drawCircle(TreadPodColors.HeartRate, radius = 3.dp.toPx(), center = segment.first())
                        } else {
                            val linePath = smoothPath(segment, area = false)
                            // Halo under the line so it stays separable from the zone
                            // bands it crosses (worst case: red line over the Z5 band).
                            drawPath(
                                path = linePath,
                                color = surfaceColor,
                                style = Stroke(
                                    width = 5.5.dp.toPx(),
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round
                                )
                            )
                            drawPath(
                                path = linePath,
                                color = TreadPodColors.HeartRate,
                                style = Stroke(
                                    width = 3.dp.toPx(),
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round
                                )
                            )
                        }
                    }

                    val lastPoint = segments.last().last()
                    drawCircle(TreadPodColors.HeartRate, radius = 4.5.dp.toPx(), center = lastPoint)
                    drawCircle(
                        color = surfaceColor,
                        radius = 4.5.dp.toPx(),
                        center = lastPoint,
                        style = Stroke(width = 2.dp.toPx())
                    )
                }
            }

            // Lap number labels at the top of each marker line.
            lapStartSeconds.forEachIndexed { index, lapStart ->
                if (lapStart > view.startSeconds && lapStart < view.endSeconds) {
                    val xDp = maxWidth *
                        (((lapStart - view.startSeconds) / view.durationSeconds).toFloat())
                            .coerceIn(0f, 1f)
                    Text(
                        text = "L${index + 1}",
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(start = (xDp - 8.dp).coerceAtLeast(0.dp))
                            .clip(RoundedCornerShape(3.dp))
                            .background(surfaceColor.copy(alpha = 0.75f))
                            .padding(horizontal = 2.dp, vertical = 1.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = axisColor
                    )
                }
            }

            if (visibleSamples.size < 2) {
                Text(
                    text = "HR trend appears once you start",
                    modifier = Modifier.align(Alignment.Center),
                    style = MaterialTheme.typography.labelMedium,
                    color = axisColor
                )
            }
            }

            // Right Y gutter: zone names aligned to the visible bands.
            Box(
                modifier = Modifier
                    .width(rightGutterWidth)
                    .fillMaxHeight()
            ) {
                for (zone in view.visibleZones) {
                    val lowerBpm = maxOf(zoneLowerFractions[zone] * hrMax, view.domainMinBpm)
                    val upperBpm = minOf(
                        (if (zone < 4) zoneLowerFractions[zone + 1] else 1.00f) * hrMax,
                        view.domainMaxBpm
                    )
                    val bandHeightDp = plotHeightDp * ((upperBpm - lowerBpm) / domainSpan)
                    if (bandHeightDp >= 11.dp) {
                        val centerY = plotTopDp + plotHeightDp * (1f - fracFor((lowerBpm + upperBpm) / 2f))
                        Text(
                            text = "Z${zone + 1}",
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(top = centerY - 7.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(zoneColor(zone))
                                .padding(horizontal = 3.dp, vertical = 1.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (zone == 4) Color.White else Color.Black
                        )
                    }
                }
            }
        }

        // Time labels padded by the gutter widths so they align with the
        // plot's left/right edges instead of the full chart row. The sample
        // min–max range stays in the accessibility description only, so it
        // cannot be confused with the domain labels on the Y axis.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = leftGutterWidth, end = rightGutterWidth),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = Format.duration(view.startSeconds),
                style = MaterialTheme.typography.labelMedium.tabular,
                color = axisColor
            )
            Text(
                text = Format.duration(view.endSeconds),
                style = MaterialTheme.typography.labelMedium.tabular,
                color = axisColor
            )
        }
    }
}

private val HR_CHART_HEIGHT = 100.dp
private val HR_CHART_HEIGHT_PAUSED = 146.dp
private const val HR_CHART_GAP_SECONDS = 15.0
private const val HR_CHART_MAX_POINTS = 360
private const val HR_CHART_BAND_ALPHA = 0.17f

private fun zoneColor(index: Int): Color = TreadPodColors.hrZoneColor(index)

@Composable
private fun IntervalBanner(
    remaining: IntervalProgress.Remaining?,
    currentSegment: IntervalPlan.Segment?,
    nextSegment: IntervalPlan.Segment?,
    totalReps: Int,
    announcementText: String?,
    onEnd: () -> Unit
) {
    val title = when (currentSegment?.kind) {
        IntervalPlan.Segment.Kind.WARM_UP -> "Warm up"
        IntervalPlan.Segment.Kind.COOL_DOWN -> "Cool down"
        IntervalPlan.Segment.Kind.REST -> "Rest"
        IntervalPlan.Segment.Kind.WORK ->
            if (totalReps > 1 && currentSegment.rep > 0) "Rep ${currentSegment.rep} of $totalReps" else "Work"
        null -> announcementText ?: "Interval"
    }
    val remainingText = when (remaining) {
        IntervalProgress.Remaining.Open -> "Open — tap LAP"
        null -> ""
        else -> Format.remaining(remaining)
    }
    val nextText = nextSegment?.let { seg ->
        val kind = when (seg.kind) {
            IntervalPlan.Segment.Kind.WARM_UP -> "Warm up"
            IntervalPlan.Segment.Kind.COOL_DOWN -> "Cool down"
            IntervalPlan.Segment.Kind.REST -> "Rest"
            IntervalPlan.Segment.Kind.WORK -> "Work"
        }
        val len = when (val l = seg.length) {
            is IntervalPlan.Segment.Length.Seconds -> Format.duration(l.seconds)
            is IntervalPlan.Segment.Length.Meters -> Format.distanceKm(l.meters)
            IntervalPlan.Segment.Length.Open -> "open"
        }
        val spd = seg.speedKph?.let { " @ ${Format.speedKph(it)}" } ?: ""
        "Next: $kind $len$spd"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.primaryContainer)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                if (remainingText.isNotEmpty()) {
                    Text(
                        text = remainingText,
                        style = MaterialTheme.typography.bodyMedium.tabular,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
            if (nextText != null) {
                Text(
                    text = nextText,
                    style = MaterialTheme.typography.labelSmall.tabular,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                )
            }
        }
        TextButton(onClick = onEnd) {
            Text("End", color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun TransportControls(
    state: RunSessionState,
    settings: RunSettings,
    coordinator: RunSessionCoordinator,
    onTapHaptic: () -> Unit,
    onRequestReset: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        when (state.phase) {
            RunSessionState.Phase.READY -> {
                Button(
                    onClick = {
                        onTapHaptic()
                        coordinator.startRun()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("START", fontSize = 16.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                }
            }
            RunSessionState.Phase.RECORDING -> {
                FilledTonalButton(
                    onClick = {
                        onTapHaptic()
                        coordinator.pauseRun()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
                    shape = RoundedCornerShape(10.dp)
                ) { Text("PAUSE", fontWeight = FontWeight.Bold) }

                Button(
                    onClick = {
                        onTapHaptic()
                        coordinator.toggleRest(settings.restSpeedKph)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = if (state.isResting) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.tertiary,
                            contentColor = MaterialTheme.colorScheme.onTertiary
                        )
                    } else {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        )
                    }
                ) { Text(if (state.isResting) "RESUME" else "REST", fontWeight = FontWeight.Bold) }

                FilledTonalButton(
                    onClick = {
                        onTapHaptic()
                        coordinator.lap()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
                    shape = RoundedCornerShape(10.dp)
                ) { Text("LAP", fontWeight = FontWeight.Bold) }
            }
            RunSessionState.Phase.PAUSED -> {
                Button(
                    onClick = {
                        onTapHaptic()
                        coordinator.startRun()
                    },
                    modifier = Modifier
                        .weight(1.3f)
                        .height(52.dp),
                    shape = RoundedCornerShape(10.dp)
                ) { Text("RESUME", fontWeight = FontWeight.Bold) }

                FilledTonalButton(
                    onClick = {
                        onTapHaptic()
                        coordinator.lap()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
                    shape = RoundedCornerShape(10.dp)
                ) { Text("LAP", fontWeight = FontWeight.Bold) }

                FilledTonalButton(
                    onClick = onRequestReset,
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
                    shape = RoundedCornerShape(10.dp)
                ) { Text("RESET", fontWeight = FontWeight.Bold) }
            }
        }
    }
}

@Composable
private fun SpeedControlsSection(
    speedKph: Double,
    settings: RunSettings,
    onStep: (Double) -> Unit,
    onSelect: (Double) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = { onStep(-RunSessionCoordinator.SPEED_STEP) },
                modifier = Modifier
                    .weight(1f)
                    .height(54.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("− 0.1", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            FilledTonalButton(
                onClick = { onStep(RunSessionCoordinator.SPEED_STEP) },
                modifier = Modifier
                    .weight(1f)
                    .height(54.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("+ 0.1", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }

        val rows = settings.presets.values.chunked(5)
        rows.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                row.forEach { value ->
                    val selected = abs(value - speedKph) < 0.01
                    Button(
                        onClick = { onSelect(value) },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 2.dp),
                        colors = if (selected) {
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    ) {
                        Text(
                            text = Format.speedKph(value),
                            style = MaterialTheme.typography.titleSmall.tabular,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
                repeat(5 - row.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun InclineControlsSection(
    inclinePercent: Double,
    onStep: (Double) -> Unit,
    onSelect: (Double) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "INCLINE (FTMS)",
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = 1.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "${Format.inclinePercent(inclinePercent)} %",
                style = MaterialTheme.typography.titleMedium.tabular,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(
                onClick = { onStep(-RunSessionCoordinator.INCLINE_STEP) },
                modifier = Modifier.height(42.dp),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp)
            ) {
                Text("−0.5", style = MaterialTheme.typography.labelLarge.tabular, fontWeight = FontWeight.Bold)
            }
            RunSessionCoordinator.INCLINE_PRESETS.forEach { preset ->
                val selected = abs(preset - inclinePercent) < 0.01
                Button(
                    onClick = { onSelect(preset) },
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 2.dp),
                    colors = if (selected) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    } else {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        )
                    }
                ) {
                    Text(
                        text = "${preset.roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium.tabular,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
            FilledTonalButton(
                onClick = { onStep(RunSessionCoordinator.INCLINE_STEP) },
                modifier = Modifier.height(42.dp),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp)
            ) {
                Text("+0.5", style = MaterialTheme.typography.labelLarge.tabular, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun LapsSection(state: RunSessionState) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "LAPS",
            style = MaterialTheme.typography.labelMedium,
            letterSpacing = 1.2.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold
        )
        state.laps.asReversed().forEach { lap ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Lap ${lap.number}", fontWeight = FontWeight.Medium)
                Text(Format.duration(lap.movingSeconds), style = MaterialTheme.typography.bodyMedium.tabular)
                Text(Format.distanceKm(lap.distanceMeters), style = MaterialTheme.typography.bodyMedium.tabular)
                Text(
                    lap.secondsPerKm?.let { Format.pace(it) } ?: "—",
                    style = MaterialTheme.typography.bodyMedium.tabular,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            letterSpacing = 0.8.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.tabular,
            fontWeight = FontWeight.Bold
        )
    }
}

private fun podStatusPresentation(status: PodStatus?, podMode: PodMode): Pair<Color, String> = when (status) {
    PodStatus.Starting -> TreadPodColors.StatusAdvertising to if (podMode == PodMode.M5_BRIDGE) "Connecting M5…" else "Footpod starting"
    PodStatus.BluetoothOff -> TreadPodColors.StatusWarning to "Bluetooth off"
    PodStatus.Unauthorized -> TreadPodColors.StatusWarning to "Permission needed"
    PodStatus.Unsupported -> TreadPodColors.StatusError to "BLE unsupported"
    is PodStatus.Failed -> TreadPodColors.StatusError to "Error: ${status.reason}"
    PodStatus.Advertising -> TreadPodColors.StatusAdvertising to if (podMode == PodMode.M5_BRIDGE) "Searching M5…" else "Advertising BLE"
    PodStatus.BridgeWaitingForWatch -> TreadPodColors.StatusWarning to "M5 · watch waiting"
    PodStatus.Connected -> TreadPodColors.StatusConnected to if (podMode == PodMode.M5_BRIDGE) "M5 + watch" else "Watch connected"
    null -> TreadPodColors.StatusWarning to "Footpod off"
}

private fun requiredBluetoothPermissions(): List<String> = buildList {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        add(Manifest.permission.BLUETOOTH_CONNECT)
        add(Manifest.permission.BLUETOOTH_ADVERTISE)
        add(Manifest.permission.BLUETOOTH_SCAN)
    } else {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
    }
}

private fun requestablePermissions(): List<String> = buildList {
    addAll(requiredBluetoothPermissions())
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}

private fun hasBluetoothPermissions(context: Context): Boolean =
    requiredBluetoothPermissions().all { permission ->
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

private fun vibrateShort(context: Context, durationMs: Long = 120L) {
    val vibrator = context.getSystemService(Vibrator::class.java) ?: return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val effect = VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE)
        vibrator.vibrate(effect)
    } else {
        @Suppress("DEPRECATION")
        vibrator.vibrate(durationMs)
    }
}
