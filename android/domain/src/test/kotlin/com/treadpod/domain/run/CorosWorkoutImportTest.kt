package com.treadpod.domain.run

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class CorosWorkoutImportTest {

    @Test
    fun `program id parses path and query share links`() {
        assertEquals(
            CorosWorkoutImport.ProgramRef("12345", "2"),
            CorosWorkoutImport.programID(
                "https://globalsharepage.coros.com/share/training/program/12345/region-2-abc"
            )
        )
        assertEquals(
            CorosWorkoutImport.ProgramRef("6789", "1"),
            CorosWorkoutImport.programID("https://example.com/x?programId=6789")
        )
        assertEquals(
            CorosWorkoutImport.ProgramRef("6789", "3"),
            CorosWorkoutImport.programID("https://example.com/x?programId=6789&region=3")
        )
        assertNull(CorosWorkoutImport.programID("not a link"))
    }

    @Test
    fun `plan converts groups pace targets and open steps to metric segments`() {
        val plan = CorosWorkoutImport.plan(fromJson = SAMPLE_JSON, restSpeedKph = 1.6)

        assertEquals("Tempo Night", plan.name)
        assertEquals(null, plan.corosProgramID)
        // warm-up + 3x(work+rest) + cool-down = 8 segments.
        assertEquals(8, plan.segments.size)
        assertEquals(3, plan.reps)

        val warmUp = plan.segments.first()
        assertEquals(IntervalPlan.Segment.Kind.WARM_UP, warmUp.kind)
        assertEquals(IntervalPlan.Segment.Length.Seconds(600.0), warmUp.length)
        // 360 s/km = 10.0 km/h.
        assertEquals(10.0, warmUp.speedKph!!, 0.0001)

        val work = plan.segments[1]
        assertEquals(IntervalPlan.Segment.Kind.WORK, work.kind)
        assertEquals(1, work.rep)
        assertEquals(IntervalPlan.Segment.Length.Meters(1000.0), work.length)
        // Pace range 300–330 s/km (315 avg) = 11.428... km/h -> 11.4.
        assertEquals(11.4, work.speedKph!!, 0.0001)

        val rest = plan.segments[2]
        assertEquals(IntervalPlan.Segment.Kind.REST, rest.kind)
        assertEquals(120.0, (rest.length as IntervalPlan.Segment.Length.Seconds).seconds, 0.0001)
        assertNull(rest.speedKph)

        val coolDown = plan.segments.last()
        assertEquals(IntervalPlan.Segment.Kind.COOL_DOWN, coolDown.kind)
        assertEquals(IntervalPlan.Segment.Length.Open, coolDown.length)

        // Ends with its own cool-down: finish speed stays at whatever the runner chooses.
        assertNull(plan.finishSpeedKph)
        assertEquals(1.6, plan.restSpeedKph, 0.0001)
    }

    @Test
    fun `plan without cool-down finishes at rest speed`() {
        val json = """
            {"result":"0000","data":{"name":"Short","exercises":[
              {"id":"1","sortNo":1,"exerciseType":2,"sets":1,"targetType":2,"targetValue":60,
               "intensityType":3,"intensityValue":300000}
            ]}}
        """.trimIndent()

        val plan = CorosWorkoutImport.plan(fromJson = json, restSpeedKph = 2.0)

        assertEquals(2.0, plan.finishSpeedKph!!, 0.0001)
        // 300000 ms/km = 300 s/km = 12.0 km/h.
        assertEquals(12.0, plan.segments.single().speedKph!!, 0.0001)
    }

    @Test
    fun `non successful COROS responses throw not found`() {
        assertThrows(CorosWorkoutImport.ImportError.NotFound::class.java) {
            CorosWorkoutImport.plan(
                fromJson = """{"result":"9999","message":"program not found"}""",
                restSpeedKph = 1.6
            )
        }
    }

    @Test
    fun `fetch by program id stamps program identity on the plan`() = runBlocking {
        var requestedUrl: String? = null
        val plan = CorosWorkoutImport.fetch(
            programID = "42",
            region = "2",
            restSpeedKph = 1.6,
            fetchText = { url ->
                requestedUrl = url
                SAMPLE_JSON
            }
        )

        assertEquals(
            "https://teamapi.coros.com/training/program/detail?id=42&region=2&supportRestExercise=1",
            requestedUrl
        )
        assertEquals("42", plan.corosProgramID)
        assertEquals("2", plan.corosRegion)
    }

    @Test
    fun `library add replaces same program and update keeps position`() {
        var stored: String? = null
        val library = WorkoutLibrary(
            loadJson = { stored },
            saveJson = { stored = it }
        )
        val first = IntervalPlan(name = "A", corosProgramID = "1", segments = emptyList(), restSpeedKph = 2.0)
        val second = IntervalPlan(name = "B", corosProgramID = "2", segments = emptyList(), restSpeedKph = 2.0)
        val firstUpdated = first.copy(name = "A2")

        library.add(first)
        library.add(second)
        var workouts = library.add(firstUpdated)
        assertEquals(listOf("A2", "B"), workouts.map { it.name })

        val secondUpdated = second.copy(name = "B2")
        workouts = library.update(secondUpdated)
        assertEquals(listOf("A2", "B2"), workouts.map { it.name })

        workouts = library.removeAt(listOf(0))
        assertEquals(listOf("B2"), workouts.map { it.name })
    }

    private companion object {
        // Pace targets are ms/km: 360000 ms/km = 360 s/km, 300000..330000 = 315 s/km avg.
        val SAMPLE_JSON = """
            {
              "result": "0000",
              "data": {
                "name": "Tempo Night",
                "exercises": [
                  {"id":"10","groupId":"0","sortNo":1,"exerciseType":1,"sets":1,
                   "targetType":2,"targetValue":600,"intensityType":3,"intensityValue":360000},
                  {"id":"20","groupId":"0","sortNo":2,"exerciseType":2,"isGroup":true,"sets":3},
                  {"id":"21","groupId":"20","sortNo":3,"exerciseType":2,"sets":1,
                   "targetType":5,"targetValue":100000,"intensityType":3,
                   "intensityValue":300000,"intensityValueExtend":330000},
                  {"id":"22","groupId":"20","sortNo":4,"exerciseType":4,"sets":1,
                   "targetType":2,"targetValue":120},
                  {"id":"30","groupId":"0","sortNo":5,"exerciseType":3,"sets":1,"targetType":1,"targetValue":0}
                ]
              }
            }
        """.trimIndent()
    }
}
