package com.treadpod.domain.run

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Saved interval workouts, newest first. Metric port of the iOS
 * `WorkoutLibrary` (which lives in UserDefaults; Android persists the same
 * JSON through DataStore/Room adapters in the data layer).
 */
class WorkoutLibrary(
    private val loadJson: () -> String?,
    private val saveJson: (String) -> Unit
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun load(): List<IntervalPlan> {
        val stored = loadJson() ?: return emptyList()
        return try {
            json.decodeFromString(stored)
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun save(workouts: List<IntervalPlan>) {
        saveJson(json.encodeToString(workouts))
    }

    /**
     * Adds a workout at the top. A workout from the same COROS program, or
     * with the same name when it has no program, is replaced, so importing
     * again picks up changes made in COROS. Returns the new library.
     */
    fun add(plan: IntervalPlan): List<IntervalPlan> {
        val workouts = load().filterNot { isSame(it, plan) }.toMutableList()
        workouts.add(0, plan)
        save(workouts)
        return workouts
    }

    /**
     * Replaces a saved workout with a fresher copy of the same COROS workout,
     * keeping its place in the list. Returns the (possibly unchanged) library.
     */
    fun update(plan: IntervalPlan): List<IntervalPlan> {
        val workouts = load().toMutableList()
        val index = workouts.indexOfFirst { isSame(it, plan) }
        if (index < 0) return workouts
        workouts[index] = plan
        save(workouts)
        return workouts
    }

    /** Removes workouts at [indexes]. Returns the new library. */
    fun removeAt(indexes: Collection<Int>): List<IntervalPlan> {
        val workouts = load().toMutableList()
        for (index in indexes.sortedDescending()) {
            if (index in workouts.indices) workouts.removeAt(index)
        }
        save(workouts)
        return workouts
    }

    companion object {
        fun isSame(a: IntervalPlan, plan: IntervalPlan): Boolean {
            val id = plan.corosProgramID
            return if (id != null) {
                a.corosProgramID == id
            } else {
                a.corosProgramID == null && a.name != null && a.name == plan.name
            }
        }
    }
}
