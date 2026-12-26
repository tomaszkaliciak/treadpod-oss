package com.treadpod.app.run

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.treadpod.domain.run.SpeedPresets
import com.treadpod.footpod.PodMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore by preferencesDataStore(name = "treadpod_settings")

/** Horizontal scope of the heart-rate trend chart on the run screen. */
enum class HrChartMode {
    /** Whole session, rescaled as moving time grows. */
    FULL,

    /** Sliding window of the most recent minutes; constant horizontal scale while running. */
    WINDOW
}

/** Metric settings snapshot (speeds in km/h). */
data class RunSettings(
    val presetMinimumKph: Double = SpeedPresets.STANDARD.minimum,
    val presetMaximumKph: Double = SpeedPresets.STANDARD.maximum,
    val presetStepKph: Double = SpeedPresets.STANDARD.step,
    val restSpeedKph: Double = SpeedPresets.DEFAULT_REST_SPEED_KPH,
    val intervalReps: Int = 3,
    val intervalWorkSeconds: Double = 300.0,
    val intervalWorkKph: Double = 14.5,
    val intervalRestSeconds: Double = 120.0,
    val intervalRestKph: Double = 1.6,
    val podMode: PodMode = PodMode.PHONE,
    val hrStrapEnabled: Boolean = false,
    val hrStrapAddress: String? = null,
    val hrStrapName: String? = null,
    val maxHeartRateBpm: Int = 190,
    /** Show the floating HR bubble over other apps while a run is active (needs overlay permission). */
    val floatingBubbleEnabled: Boolean = false,
    val hrChartMode: HrChartMode = HrChartMode.WINDOW,
    val hrChartWindowMinutes: Int = DEFAULT_HR_CHART_WINDOW_MINUTES
) {
    companion object {
        const val DEFAULT_HR_CHART_WINDOW_MINUTES = 10
        const val MIN_HR_CHART_WINDOW_MINUTES = 2
        const val MAX_HR_CHART_WINDOW_MINUTES = 30
    }
    val presets: SpeedPresets
        get() = SpeedPresets(
            minimum = presetMinimumKph,
            maximum = presetMaximumKph,
            step = presetStepKph
        )
}

/** DataStore-backed settings + workout library publisher used by the domain library model. */
class SettingsStore(context: Context) {

    private val dataStore = context.applicationContext.settingsDataStore

    val settings: Flow<RunSettings> = dataStore.data.map { prefs ->
        RunSettings(
            presetMinimumKph = prefs[PRESET_MINIMUM] ?: SpeedPresets.STANDARD.minimum,
            presetMaximumKph = prefs[PRESET_MAXIMUM] ?: SpeedPresets.STANDARD.maximum,
            presetStepKph = prefs[PRESET_STEP] ?: SpeedPresets.STANDARD.step,
            restSpeedKph = prefs[REST_SPEED] ?: SpeedPresets.DEFAULT_REST_SPEED_KPH,
            intervalReps = prefs[INTERVAL_REPS] ?: 3,
            intervalWorkSeconds = prefs[INTERVAL_WORK_SECONDS] ?: 300.0,
            intervalWorkKph = prefs[INTERVAL_WORK_KPH] ?: 14.5,
            intervalRestSeconds = prefs[INTERVAL_REST_SECONDS] ?: 120.0,
            intervalRestKph = prefs[INTERVAL_REST_KPH] ?: 1.6,
            podMode = prefs[POD_MODE]?.let { name ->
                PodMode.entries.firstOrNull { it.name == name }
            } ?: PodMode.PHONE,
            hrStrapEnabled = prefs[HR_STRAP_ENABLED] ?: false,
            hrStrapAddress = prefs[HR_STRAP_ADDRESS],
            hrStrapName = prefs[HR_STRAP_NAME],
            maxHeartRateBpm = prefs[MAX_HEART_RATE_BPM] ?: 190,
            floatingBubbleEnabled = prefs[FLOATING_BUBBLE_ENABLED] ?: false,
            hrChartMode = prefs[HR_CHART_MODE]?.let { name ->
                HrChartMode.entries.firstOrNull { it.name == name }
            } ?: HrChartMode.WINDOW,
            hrChartWindowMinutes = (prefs[HR_CHART_WINDOW_MINUTES]
                ?: RunSettings.DEFAULT_HR_CHART_WINDOW_MINUTES)
                .coerceIn(RunSettings.MIN_HR_CHART_WINDOW_MINUTES, RunSettings.MAX_HR_CHART_WINDOW_MINUTES)
        )
    }

    suspend fun save(settings: RunSettings) {
        dataStore.edit { prefs ->
            prefs[PRESET_MINIMUM] = settings.presetMinimumKph
            prefs[PRESET_MAXIMUM] = settings.presetMaximumKph
            prefs[PRESET_STEP] = settings.presetStepKph
            prefs[REST_SPEED] = settings.restSpeedKph
            prefs[INTERVAL_REPS] = settings.intervalReps
            prefs[INTERVAL_WORK_SECONDS] = settings.intervalWorkSeconds
            prefs[INTERVAL_WORK_KPH] = settings.intervalWorkKph
            prefs[INTERVAL_REST_SECONDS] = settings.intervalRestSeconds
            prefs[INTERVAL_REST_KPH] = settings.intervalRestKph
            prefs[POD_MODE] = settings.podMode.name
            prefs[HR_STRAP_ENABLED] = settings.hrStrapEnabled
            if (settings.hrStrapAddress != null) {
                prefs[HR_STRAP_ADDRESS] = settings.hrStrapAddress
            } else {
                prefs.remove(HR_STRAP_ADDRESS)
            }
            if (settings.hrStrapName != null) {
                prefs[HR_STRAP_NAME] = settings.hrStrapName
            } else {
                prefs.remove(HR_STRAP_NAME)
            }
            prefs[MAX_HEART_RATE_BPM] = settings.maxHeartRateBpm
            prefs[FLOATING_BUBBLE_ENABLED] = settings.floatingBubbleEnabled
            prefs[HR_CHART_MODE] = settings.hrChartMode.name
            prefs[HR_CHART_WINDOW_MINUTES] = settings.hrChartWindowMinutes.coerceIn(
                RunSettings.MIN_HR_CHART_WINDOW_MINUTES,
                RunSettings.MAX_HR_CHART_WINDOW_MINUTES
            )
        }
    }

    val workoutLibraryJson: Flow<String?> = dataStore.data.map { it[WORKOUT_LIBRARY] }

    suspend fun saveWorkoutLibrary(json: String) {
        dataStore.edit { it[WORKOUT_LIBRARY] = json }
    }

    companion object {
        private val PRESET_MINIMUM = doublePreferencesKey("speedPresetMinimumKph")
        private val PRESET_MAXIMUM = doublePreferencesKey("speedPresetMaximumKph")
        private val PRESET_STEP = doublePreferencesKey("speedPresetStepKph")
        private val REST_SPEED = doublePreferencesKey("restSpeedKph")
        private val INTERVAL_REPS = intPreferencesKey("intervalReps")
        private val INTERVAL_WORK_SECONDS = doublePreferencesKey("intervalWorkSecondsKph")
        private val INTERVAL_WORK_KPH = doublePreferencesKey("intervalWorkKph")
        private val INTERVAL_REST_SECONDS = doublePreferencesKey("intervalRestSeconds")
        private val INTERVAL_REST_KPH = doublePreferencesKey("intervalRestKph")
        private val POD_MODE = stringPreferencesKey("podMode")
        private val HR_STRAP_ENABLED = booleanPreferencesKey("hrStrapEnabled")
        private val HR_STRAP_ADDRESS = stringPreferencesKey("hrStrapAddress")
        private val HR_STRAP_NAME = stringPreferencesKey("hrStrapName")
        private val MAX_HEART_RATE_BPM = intPreferencesKey("maxHeartRateBpm")
        private val FLOATING_BUBBLE_ENABLED = booleanPreferencesKey("floatingBubbleEnabled")
        private val HR_CHART_MODE = stringPreferencesKey("hrChartMode")
        private val HR_CHART_WINDOW_MINUTES = intPreferencesKey("hrChartWindowMinutes")
        private val WORKOUT_LIBRARY = stringPreferencesKey("workoutLibrary")
    }
}
