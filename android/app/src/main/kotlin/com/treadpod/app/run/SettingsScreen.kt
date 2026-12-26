package com.treadpod.app.run

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.treadpod.footpod.PodMode
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.treadpod.domain.run.RunSessionCoordinator
import com.treadpod.domain.run.SpeedPresets
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Settings screen for speed preset buttons and rest speed (km/h). */
@Composable
fun SettingsScreen(
    settingsStore: SettingsStore,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val hrClient = remember(context) { AppGraph.hrStrapClient(context) }
    val discoveredStraps by hrClient.discoveredStraps.collectAsState()
    val loaded by settingsStore.settings.collectAsState(initial = null)
    val scope = rememberCoroutineScope()

    val defaults = RunSettings()
    var initialized by rememberSaveable { mutableStateOf(false) }
    var minimum by rememberSaveable { mutableStateOf(defaults.presetMinimumKph.toFloat()) }
    var maximum by rememberSaveable { mutableStateOf(defaults.presetMaximumKph.toFloat()) }
    var step by rememberSaveable { mutableStateOf(defaults.presetStepKph.toFloat()) }
    var restSpeed by rememberSaveable { mutableStateOf(defaults.restSpeedKph.toFloat()) }
    var podMode by rememberSaveable { mutableStateOf(defaults.podMode) }
    var hrStrapEnabled by rememberSaveable { mutableStateOf(defaults.hrStrapEnabled) }
    var hrStrapAddress by rememberSaveable { mutableStateOf<String?>(defaults.hrStrapAddress) }
    var hrStrapName by rememberSaveable { mutableStateOf<String?>(defaults.hrStrapName) }
    var maxHr by rememberSaveable { mutableStateOf(defaults.maxHeartRateBpm.toFloat()) }
    var floatingBubbleEnabled by rememberSaveable { mutableStateOf(defaults.floatingBubbleEnabled) }
    var hrChartMode by rememberSaveable { mutableStateOf(defaults.hrChartMode) }
    var hrChartWindowMinutes by rememberSaveable {
        mutableStateOf(defaults.hrChartWindowMinutes.toFloat())
    }
    var showStrapPicker by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var canDrawOverlays by remember { mutableStateOf(Settings.canDrawOverlays(context)) }

    // Refresh the overlay-permission state when returning from system settings.
    val activityLifecycle = (context as? ComponentActivity)?.lifecycle
    DisposableEffect(activityLifecycle) {
        if (activityLifecycle == null) return@DisposableEffect onDispose { }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canDrawOverlays = Settings.canDrawOverlays(context)
            }
        }
        activityLifecycle.addObserver(observer)
        onDispose { activityLifecycle.removeObserver(observer) }
    }

    LaunchedEffect(loaded) {
        val value = loaded ?: return@LaunchedEffect
        if (!initialized) {
            minimum = value.presetMinimumKph.toFloat()
            maximum = value.presetMaximumKph.toFloat()
            step = value.presetStepKph.toFloat()
            restSpeed = value.restSpeedKph.toFloat()
            podMode = value.podMode
            hrStrapEnabled = value.hrStrapEnabled
            hrStrapAddress = value.hrStrapAddress
            hrStrapName = value.hrStrapName
            maxHr = value.maxHeartRateBpm.toFloat()
            floatingBubbleEnabled = value.floatingBubbleEnabled
            hrChartMode = value.hrChartMode
            hrChartWindowMinutes = value.hrChartWindowMinutes.toFloat()
            initialized = true
        }
    }
    val current = loaded ?: defaults

    fun currentDraft(): RunSettings = current.copy(
        presetMinimumKph = round1(minimum.toDouble()),
        presetMaximumKph = round1(maximum.toDouble()),
        presetStepKph = step.toDouble(),
        restSpeedKph = round1(restSpeed.toDouble()),
        podMode = podMode,
        hrStrapEnabled = hrStrapEnabled,
        hrStrapAddress = hrStrapAddress,
        hrStrapName = hrStrapName,
        maxHeartRateBpm = maxHr.roundToInt().coerceIn(
            RunSessionCoordinator.MIN_HR_MAX_BPM,
            RunSessionCoordinator.MAX_HR_MAX_BPM
        ),
        floatingBubbleEnabled = floatingBubbleEnabled,
        hrChartMode = hrChartMode,
        hrChartWindowMinutes = hrChartWindowMinutes.roundToInt().coerceIn(
            RunSettings.MIN_HR_CHART_WINDOW_MINUTES,
            RunSettings.MAX_HR_CHART_WINDOW_MINUTES
        )
    )

    // Auto-save whenever any setting changes so navigating back or jumping to
    // Android's overlay permission screen never discards user changes.
    LaunchedEffect(
        initialized,
        minimum,
        maximum,
        step,
        restSpeed,
        podMode,
        hrStrapEnabled,
        hrStrapAddress,
        hrStrapName,
        maxHr,
        floatingBubbleEnabled,
        hrChartMode,
        hrChartWindowMinutes
    ) {
        if (!initialized) return@LaunchedEffect
        settingsStore.save(currentDraft())
    }

    if (showStrapPicker) {
        DisposableEffect(Unit) {
            hrClient.startDiscovery()
            onDispose { hrClient.stopDiscovery() }
        }
        AlertDialog(
            onDismissRequest = { showStrapPicker = false },
            title = { Text("Select HR strap") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (discoveredStraps.isEmpty()) {
                        Text(
                            "Scanning for nearby BLE heart rate straps (0x180D)… Make sure your strap is awake.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        discoveredStraps.forEach { strap ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        hrStrapAddress = strap.address
                                        hrStrapName = strap.name
                                        showStrapPicker = false
                                    }
                                    .padding(vertical = 8.dp)
                            ) {
                                Text(strap.name, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "${strap.address}  ·  ${strap.rssi} dBm",
                                    style = MaterialTheme.typography.bodySmall.tabular,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showStrapPicker = false }) { Text("Close") }
            }
        )
    }

    val presets = SpeedPresets(
        minimum = minimum.toDouble(),
        maximum = maximum.toDouble(),
        step = step.toDouble()
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = onBack, shape = RoundedCornerShape(12.dp)) { Text("Back") }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Speed buttons (km/h)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("Lowest: ${Format.speedKph(minimum.toDouble())} km/h", style = MaterialTheme.typography.bodyMedium.tabular)
                Slider(
                    value = minimum,
                    onValueChange = { minimum = minOf(it, maximum) },
                    valueRange = SpeedPresets.RANGE.start.toFloat()..SpeedPresets.RANGE.endInclusive.toFloat()
                )
                Text("Highest: ${Format.speedKph(maximum.toDouble())} km/h", style = MaterialTheme.typography.bodyMedium.tabular)
                Slider(
                    value = maximum,
                    onValueChange = { maximum = maxOf(it, minimum) },
                    valueRange = SpeedPresets.RANGE.start.toFloat()..SpeedPresets.RANGE.endInclusive.toFloat()
                )

                Text("Step: ${Format.speedKph(step.toDouble())} km/h", style = MaterialTheme.typography.bodyMedium.tabular)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SpeedPresets.STEPS.forEach { option ->
                        val selected = abs(option - step.toDouble()) < 0.001
                        Button(
                            onClick = { step = option.toFloat() },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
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
                            Text(Format.speedKph(option), style = MaterialTheme.typography.labelLarge.tabular)
                        }
                    }
                }

                Text(
                    presets.values.joinToString("  ·  ") { Format.speedKph(it) } + " km/h",
                    style = MaterialTheme.typography.bodySmall.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "Up to ${SpeedPresets.MAX_COUNT} buttons, five per row. On the run screen, − and + change speed by 0.1 km/h.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Rest intervals", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("Rest speed: ${Format.speedKph(restSpeed.toDouble())} km/h", style = MaterialTheme.typography.bodyMedium.tabular)
                Slider(
                    value = restSpeed,
                    onValueChange = { restSpeed = it },
                    valueRange = SpeedPresets.REST_RANGE.start.toFloat()..SpeedPresets.REST_RANGE.endInclusive.toFloat()
                )
                Text(
                    "REST drops to this speed. Tap RESUME to go back to the speed you were running.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Footpod & Sensors", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("Footpod transport", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        PodMode.PHONE to "Phone BLE",
                        PodMode.M5_BRIDGE to "M5NanoC6"
                    ).forEach { (option, label) ->
                        val selected = podMode == option
                        Button(
                            onClick = { podMode = option },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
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
                            Text(label, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                        }
                    }
                }
                Text(
                    "Use M5NanoC6 if your phone is paired with the COROS app and refuses a second footpod link.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("BLE Heart Rate strap", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            "Reads live BPM from a standard 0x180D strap (e.g. CooSpo H9Z).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = hrStrapEnabled,
                        onCheckedChange = { hrStrapEnabled = it }
                    )
                }
                if (hrStrapEnabled) {
                    val selectedLabel = when {
                        hrStrapName != null && hrStrapAddress != null -> "$hrStrapName ($hrStrapAddress)"
                        hrStrapAddress != null -> hrStrapAddress!!
                        else -> "No strap selected"
                    }
                    Text(
                        text = "Selected: $selectedLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { showStrapPicker = true },
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(if (hrStrapAddress == null) "Choose strap" else "Change strap")
                        }
                        if (hrStrapAddress != null) {
                            TextButton(
                                onClick = {
                                    hrStrapAddress = null
                                    hrStrapName = null
                                }
                            ) {
                                Text("Clear")
                            }
                        }
                    }
                    Text(
                        text = "HR Max: ${maxHr.roundToInt()} bpm",
                        style = MaterialTheme.typography.bodyMedium.tabular
                    )
                    Slider(
                        value = maxHr,
                        onValueChange = { maxHr = it },
                        valueRange = RunSessionCoordinator.MIN_HR_MAX_BPM.toFloat()..
                            RunSessionCoordinator.MAX_HR_MAX_BPM.toFloat()
                    )
                    Text(
                        text = "HR chart: " + if (hrChartMode == HrChartMode.WINDOW) {
                            "last ${hrChartWindowMinutes.roundToInt()} min"
                        } else {
                            "full run"
                        },
                        style = MaterialTheme.typography.bodyMedium.tabular
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            HrChartMode.FULL to "Full run",
                            HrChartMode.WINDOW to "Last window"
                        ).forEach { (option, label) ->
                            val selected = hrChartMode == option
                            Button(
                                onClick = { hrChartMode = option },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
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
                                Text(label, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                            }
                        }
                    }
                    if (hrChartMode == HrChartMode.WINDOW) {
                        Text(
                            text = "Window: ${hrChartWindowMinutes.roundToInt()} min",
                            style = MaterialTheme.typography.bodyMedium.tabular
                        )
                        Slider(
                            value = hrChartWindowMinutes,
                            onValueChange = { hrChartWindowMinutes = it },
                            valueRange = RunSettings.MIN_HR_CHART_WINDOW_MINUTES.toFloat()..
                                RunSettings.MAX_HR_CHART_WINDOW_MINUTES.toFloat(),
                            steps = RunSettings.MAX_HR_CHART_WINDOW_MINUTES -
                                RunSettings.MIN_HR_CHART_WINDOW_MINUTES - 1
                        )
                    }
                    Text(
                        text = "The chart's zone bands adapt to the effort in view, so only the zones you are actually using fill the height.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Floating HR bubble", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            "Shows HR, timer and speed over other apps (e.g. YouTube) while running. Drag it; tap to open TreadPod.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = floatingBubbleEnabled,
                        onCheckedChange = { enabled ->
                            floatingBubbleEnabled = enabled
                            if (enabled && !Settings.canDrawOverlays(context)) {
                                runCatching {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                    )
                                }
                            }
                        }
                    )
                }
                if (floatingBubbleEnabled && !canDrawOverlays) {
                    Text(
                        text = "Android permission needed: allow “Display over other apps” for TreadPod.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                )
                            }
                        },
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Allow display over other apps")
                    }
                }
            }
        }

        Button(
            enabled = !saving,
            onClick = {
                saving = true
                scope.launch {
                    try {
                        settingsStore.save(currentDraft())
                    } finally {
                        saving = false
                    }
                    onBack()
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = RoundedCornerShape(14.dp)
        ) {
            Text(if (saving) "Saving…" else "Done", fontWeight = FontWeight.SemiBold)
        }
    }
}

private fun round1(value: Double): Double = (value * 10).roundToInt() / 10.0
