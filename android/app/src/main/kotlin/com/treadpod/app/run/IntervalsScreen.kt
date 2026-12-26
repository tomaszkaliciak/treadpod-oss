package com.treadpod.app.run

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import kotlin.math.roundToInt
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.treadpod.domain.run.CorosWorkoutImport
import com.treadpod.domain.run.IntervalPlan
import com.treadpod.domain.run.WorkoutLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Interval setup + COROS link import + saved workout library.
 * All speeds are km/h.
 */
@Composable
fun IntervalsScreen(
    settingsStore: SettingsStore,
    onBack: () -> Unit,
    onStartPlan: (IntervalPlan) -> Unit
) {
    val loadedSettings by settingsStore.settings.collectAsState(initial = null)
    val scope = rememberCoroutineScope()

    val defaults = RunSettings()
    var initialized by rememberSaveable { mutableStateOf(false) }
    var reps by rememberSaveable { mutableStateOf(defaults.intervalReps.toFloat()) }
    var workSeconds by rememberSaveable { mutableStateOf(defaults.intervalWorkSeconds.toFloat()) }
    var workKph by rememberSaveable { mutableStateOf(defaults.intervalWorkKph.toFloat()) }
    var restSeconds by rememberSaveable { mutableStateOf(defaults.intervalRestSeconds.toFloat()) }
    var restKph by rememberSaveable { mutableStateOf(defaults.intervalRestKph.toFloat()) }
    var usePaceInput by rememberSaveable { mutableStateOf(false) }
    var workPaceSec by rememberSaveable { mutableStateOf(kphToPaceSec(defaults.intervalWorkKph.toFloat(), 150f, 720f)) }
    var restPaceSec by rememberSaveable { mutableStateOf(kphToPaceSec(defaults.intervalRestKph.toFloat(), 240f, 1800f)) }

    LaunchedEffect(loadedSettings) {
        val value = loadedSettings ?: return@LaunchedEffect
        if (!initialized) {
            reps = value.intervalReps.toFloat()
            workSeconds = value.intervalWorkSeconds.toFloat()
            workKph = value.intervalWorkKph.toFloat()
            restSeconds = value.intervalRestSeconds.toFloat()
            restKph = value.intervalRestKph.toFloat()
            workPaceSec = kphToPaceSec(workKph, 150f, 720f)
            restPaceSec = kphToPaceSec(restKph, 240f, 1800f)
            initialized = true
        }
    }
    val settings = loadedSettings ?: defaults

    var linkText by rememberSaveable { mutableStateOf("") }
    var importStatus by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var importedPlan by remember { mutableStateOf<IntervalPlan?>(null) }

    val libraryJson by settingsStore.workoutLibraryJson.collectAsState(initial = null)
    val library = remember(libraryJson, settingsStore) {
        WorkoutLibrary(
            loadJson = { libraryJson },
            saveJson = { newJson ->
                AppGraph.appScope.launch { settingsStore.saveWorkoutLibrary(newJson) }
            }
        )
    }
    val savedWorkouts = remember(libraryJson) { library.load() }

    val simplePlan = IntervalPlan(
        reps = reps.toInt().coerceIn(IntervalPlan.REPS_RANGE),
        workSeconds = workSeconds.toDouble(),
        workKph = workKph.toDouble(),
        restSeconds = restSeconds.toDouble(),
        restKph = restKph.toDouble()
    ).copy(
        name = "${reps.toInt().coerceAtLeast(1)} × ${Format.duration(workSeconds.toDouble())} " +
            "at ${Format.speedKph(workKph.toDouble())} km/h"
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
            Text("Intervals", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = onBack, shape = RoundedCornerShape(12.dp)) { Text("Back") }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Simple intervals", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                StepperRow(
                    label = "${reps.toInt()} reps",
                    onDecrement = { reps = (reps.toInt() - 1).coerceIn(IntervalPlan.REPS_RANGE).toFloat() },
                    onIncrement = { reps = (reps.toInt() + 1).coerceIn(IntervalPlan.REPS_RANGE).toFloat() }
                )
                Slider(value = reps, onValueChange = { reps = it.roundToInt().toFloat() }, valueRange = 1f..20f, steps = 18)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(false to "km/h", true to "min/km").forEach { (isPace, label) ->
                        val selected = usePaceInput == isPace
                        Button(
                            onClick = {
                                if (isPace && !usePaceInput) {
                                    workPaceSec = kphToPaceSec(workKph, 150f, 720f)
                                    restPaceSec = kphToPaceSec(restKph, 240f, 1800f)
                                }
                                usePaceInput = isPace
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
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

                StepperRow(
                    label = "Work time: ${Format.duration(workSeconds.toDouble())}",
                    onDecrement = { workSeconds = snapSeconds(workSeconds - 15f, 15f, 3600f) },
                    onIncrement = { workSeconds = snapSeconds(workSeconds + 15f, 15f, 3600f) }
                )
                Slider(
                    value = workSeconds,
                    onValueChange = { workSeconds = snapSeconds(it, 15f, 3600f) },
                    valueRange = 15f..3600f
                )
                if (usePaceInput) {
                    StepperRow(
                        label = "Work pace: ${Format.pace(workPaceSec.toDouble())} (${Format.speedKph(workKph.toDouble())} km/h)",
                        onDecrement = {
                            workPaceSec = snapPace5(workPaceSec - 5f, 150f, 720f)
                            workKph = paceSecToKph(workPaceSec, 1f, 24f)
                        },
                        onIncrement = {
                            workPaceSec = snapPace5(workPaceSec + 5f, 150f, 720f)
                            workKph = paceSecToKph(workPaceSec, 1f, 24f)
                        }
                    )
                    Slider(
                        value = workPaceSec,
                        onValueChange = {
                            workPaceSec = snapPace5(it, 150f, 720f)
                            workKph = paceSecToKph(workPaceSec, 1f, 24f)
                        },
                        valueRange = 150f..720f
                    )
                } else {
                    StepperRow(
                        label = "Work speed: ${Format.speedKph(workKph.toDouble())} km/h (${Format.pace(3600.0 / workKph.coerceAtLeast(0.1f))})",
                        onDecrement = {
                            workKph = snapTenth(workKph - 0.1f, 1f, 24f)
                            workPaceSec = kphToPaceSec(workKph, 150f, 720f)
                        },
                        onIncrement = {
                            workKph = snapTenth(workKph + 0.1f, 1f, 24f)
                            workPaceSec = kphToPaceSec(workKph, 150f, 720f)
                        }
                    )
                    Slider(
                        value = workKph,
                        onValueChange = {
                            workKph = snapTenth(it, 1f, 24f)
                            workPaceSec = kphToPaceSec(workKph, 150f, 720f)
                        },
                        valueRange = 1f..24f
                    )
                }

                StepperRow(
                    label = "Rest time: ${Format.duration(restSeconds.toDouble())}",
                    onDecrement = { restSeconds = snapSeconds(restSeconds - 15f, 15f, 1800f) },
                    onIncrement = { restSeconds = snapSeconds(restSeconds + 15f, 15f, 1800f) }
                )
                Slider(
                    value = restSeconds,
                    onValueChange = { restSeconds = snapSeconds(it, 15f, 1800f) },
                    valueRange = 15f..1800f
                )
                if (usePaceInput) {
                    StepperRow(
                        label = "Rest pace: ${Format.pace(restPaceSec.toDouble())} (${Format.speedKph(restKph.toDouble())} km/h)",
                        onDecrement = {
                            restPaceSec = snapPace5(restPaceSec - 15f, 240f, 1800f)
                            restKph = paceSecToKph(restPaceSec, 1f, 8f)
                        },
                        onIncrement = {
                            restPaceSec = snapPace5(restPaceSec + 15f, 240f, 1800f)
                            restKph = paceSecToKph(restPaceSec, 1f, 8f)
                        }
                    )
                    Slider(
                        value = restPaceSec,
                        onValueChange = {
                            restPaceSec = snapPace5(it, 240f, 1800f)
                            restKph = paceSecToKph(restPaceSec, 1f, 8f)
                        },
                        valueRange = 240f..1800f
                    )
                } else {
                    StepperRow(
                        label = "Rest speed: ${Format.speedKph(restKph.toDouble())} km/h (${Format.pace(3600.0 / restKph.coerceAtLeast(0.1f))})",
                        onDecrement = {
                            restKph = snapTenth(restKph - 0.1f, 1f, 8f)
                            restPaceSec = kphToPaceSec(restKph, 240f, 1800f)
                        },
                        onIncrement = {
                            restKph = snapTenth(restKph + 0.1f, 1f, 8f)
                            restPaceSec = kphToPaceSec(restKph, 240f, 1800f)
                        }
                    )
                    Slider(
                        value = restKph,
                        onValueChange = {
                            restKph = snapTenth(it, 1f, 8f)
                            restPaceSec = kphToPaceSec(restKph, 240f, 1800f)
                        },
                        valueRange = 1f..8f
                    )
                }

                Text(
                    "Plan: ${Format.planSummary(simplePlan)}",
                    style = MaterialTheme.typography.bodySmall.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        shape = RoundedCornerShape(12.dp),
                        onClick = {
                            AppGraph.appScope.launch {
                                settingsStore.save(
                                    settings.copy(
                                        intervalReps = reps.toInt(),
                                        intervalWorkSeconds = workSeconds.toDouble(),
                                        intervalWorkKph = workKph.toDouble(),
                                        intervalRestSeconds = restSeconds.toDouble(),
                                        intervalRestKph = restKph.toDouble()
                                    )
                                )
                            }
                            onStartPlan(simplePlan)
                        }
                    ) {
                        Text("Start intervals")
                    }
                    FilledTonalButton(
                        shape = RoundedCornerShape(12.dp),
                        onClick = { library.add(simplePlan) }
                    ) {
                        Text("Save to library")
                    }
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Import from COROS link", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "In COROS, open the workout, tap Share and copy the link, then paste it here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = linkText,
                    onValueChange = { linkText = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("COROS workout link") },
                    shape = RoundedCornerShape(12.dp),
                    minLines = 2
                )
                Button(
                    shape = RoundedCornerShape(12.dp),
                    enabled = !importing && linkText.isNotBlank(),
                    onClick = {
                        importing = true
                        importStatus = null
                        scope.launch {
                            try {
                                val plan = withContext(Dispatchers.IO) {
                                    CorosWorkoutImport.fetch(
                                        fromText = linkText,
                                        restSpeedKph = settings.restSpeedKph
                                    )
                                }
                                importedPlan = plan
                                importStatus = "Imported: ${plan.name ?: "COROS workout"} (${plan.reps} reps)"
                            } catch (e: Exception) {
                                importedPlan = null
                                importStatus = e.message ?: "Import failed"
                            } finally {
                                importing = false
                            }
                        }
                    }
                ) {
                    Text(if (importing) "Importing…" else "Import")
                }

                importStatus?.let { Text(it) }

                importedPlan?.let { plan ->
                    Text("Preview: ${Format.planSummary(plan)}", style = MaterialTheme.typography.bodyMedium.tabular)
                    plan.segments.take(12).forEach { segment ->
                        Text(formatSegment(segment), style = MaterialTheme.typography.bodySmall.tabular)
                    }
                    if (plan.segments.size > 12) {
                        Text("… and ${plan.segments.size - 12} more steps", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(shape = RoundedCornerShape(12.dp), onClick = { onStartPlan(plan) }) { Text("Start workout") }
                        FilledTonalButton(shape = RoundedCornerShape(12.dp), onClick = { library.add(plan) }) { Text("Save to library") }
                    }
                }
            }
        }

        if (savedWorkouts.isNotEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Saved workouts", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    savedWorkouts.forEachIndexed { index, plan ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(plan.name ?: "COROS workout", fontWeight = FontWeight.SemiBold)
                                Text(
                                    Format.planSummary(plan),
                                    style = MaterialTheme.typography.bodySmall.tabular,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(onClick = { onStartPlan(plan) }) { Text("Start") }
                            TextButton(onClick = { library.removeAt(listOf(index)) }) { Text("Delete") }
                        }
                    }
                }
            }
        }
    }
}

private fun formatSegment(segment: IntervalPlan.Segment): String {
    val kind = when (segment.kind) {
        IntervalPlan.Segment.Kind.WARM_UP -> "Warm up"
        IntervalPlan.Segment.Kind.WORK -> "Work"
        IntervalPlan.Segment.Kind.REST -> "Rest"
        IntervalPlan.Segment.Kind.COOL_DOWN -> "Cool down"
    }
    val length = when (val l = segment.length) {
        is IntervalPlan.Segment.Length.Seconds -> Format.duration(l.seconds)
        is IntervalPlan.Segment.Length.Meters -> String.format(Locale.US, "%.0f m", l.meters)
        IntervalPlan.Segment.Length.Open -> "open (lap button)"
    }
    val speed = segment.speedKph?.let { " · ${Format.speedKph(it)} km/h" } ?: ""
    val rep = if (segment.kind == IntervalPlan.Segment.Kind.WORK && segment.rep > 0) {
        " rep ${segment.rep}:"
    } else {
        ""
    }
    return "$kind$rep $length$speed"
}

@Composable
private fun StepperRow(
    label: String,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.tabular,
            modifier = Modifier.weight(1f)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilledTonalButton(
                onClick = onDecrement,
                shape = RoundedCornerShape(10.dp)
            ) { Text("−", fontWeight = FontWeight.Bold) }
            FilledTonalButton(
                onClick = onIncrement,
                shape = RoundedCornerShape(10.dp)
            ) { Text("+", fontWeight = FontWeight.Bold) }
        }
    }
}

private fun snapSeconds(value: Float, min: Float, max: Float): Float =
    (((value / 15f).roundToInt() * 15f)).coerceIn(min, max)

private fun snapTenth(value: Float, min: Float, max: Float): Float =
    ((value * 10f).roundToInt() / 10f).coerceIn(min, max)

private fun snapPace5(value: Float, minSec: Float, maxSec: Float): Float =
    (((value / 5f).roundToInt() * 5f)).coerceIn(minSec, maxSec)

private fun kphToPaceSec(kph: Float, minSec: Float, maxSec: Float): Float =
    snapPace5(3600f / kph.coerceAtLeast(0.5f), minSec, maxSec)

private fun paceSecToKph(paceSec: Float, minKph: Float, maxKph: Float): Float =
    snapTenth(3600f / paceSec.coerceAtLeast(1f), minKph, maxKph)
