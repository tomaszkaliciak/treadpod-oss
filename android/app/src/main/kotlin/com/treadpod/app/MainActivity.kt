package com.treadpod.app

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.treadpod.app.run.AppGraph
import com.treadpod.app.run.IntervalsScreen
import com.treadpod.app.run.RunScreen
import com.treadpod.app.run.RunSettings
import com.treadpod.app.run.SettingsScreen
import com.treadpod.app.run.TreadPodTheme
import com.treadpod.app.service.RunService
import com.treadpod.domain.run.IntervalPlan

/**
 * Production TreadPod activity. Background footpod advertising and the 1 Hz
 * ticker live in [RunService]; this activity renders the shared
 * [com.treadpod.domain.run.RunSessionCoordinator] state.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TreadPodTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    TreadPodApp(
                        onExitApp = {
                            AppGraph.coordinator(this).stopRun()
                            stopService(RunService.startIntent(this))
                            finishAndRemoveTask()
                        }
                    )
                }
            }
        }
    }
}

private const val ROUTE_RUN = "run"
private const val ROUTE_INTERVALS = "intervals"
private const val ROUTE_SETTINGS = "settings"

@Composable
private fun TreadPodApp(onExitApp: () -> Unit) {
    val context = LocalContext.current
    val nav = rememberNavController()
    val coordinator = remember(context) { AppGraph.coordinator(context) }
    val settingsStore = remember(context) { AppGraph.settingsStore(context) }
    val settings by settingsStore.settings.collectAsState(initial = RunSettings())

    fun startPlan(plan: IntervalPlan) {
        coordinator.startIntervals(plan)
        nav.navigate(ROUTE_RUN) {
            popUpTo(ROUTE_RUN) { inclusive = false }
            launchSingleTop = true
        }
    }

    NavHost(navController = nav, startDestination = ROUTE_RUN) {
        composable(ROUTE_RUN) {
            RunScreen(
                coordinator = coordinator,
                settings = settings,
                onOpenIntervals = { nav.navigate(ROUTE_INTERVALS) },
                onOpenSettings = { nav.navigate(ROUTE_SETTINGS) },
                onStartService = { startRunService(context) },
                onExitApp = onExitApp
            )
        }
        composable(ROUTE_INTERVALS) {
            IntervalsScreen(
                settingsStore = settingsStore,
                onBack = { nav.popBackStack() },
                onStartPlan = { plan -> startPlan(plan) }
            )
        }
        composable(ROUTE_SETTINGS) {
            SettingsScreen(
                settingsStore = settingsStore,
                onBack = { nav.popBackStack() }
            )
        }
    }
}

private fun startRunService(context: Context) {
    ContextCompat.startForegroundService(
        context,
        RunService.startIntent(context)
    )
}
