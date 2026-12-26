package com.treadpod.domain.run

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.round

/**
 * Imports a workout from a COROS share link (from the COROS app or Training Hub).
 * Metric port of ios/TreadPod/Run/CorosWorkoutImport.swift: pace targets are
 * converted to km/h here instead of mph.
 *
 * The link's program id is read from COROS's public, unauthenticated program
 * endpoint, the one the Training Hub page itself uses. It is not a documented
 * API, so it may change. Format, as seen 2026-11-19:
 * - exercises sorted by `sortNo`; a group (`isGroup`) repeats its children
 *   (`groupId` = group's `id`) `sets` times
 * - `exerciseType`: 1 warm-up, 2 work, 3 cool-down, 4 rest
 * - `targetType`: 2 time in seconds, 5 distance in centimeters, 1 with value 0 open
 * - `intensityType` 3 is pace, `intensityValue`...`intensityValueExtend` in
 *   milliseconds per kilometer
 */
object CorosWorkoutImport {

    sealed class ImportError(message: String) : Exception(message) {
        data object NotACorosLink : ImportError(
            "That isn't a COROS workout link. In COROS, open the workout, tap Share and copy the link."
        )

        data class NotFound(val detail: String) : ImportError(
            "COROS didn't return the workout ($detail). Check it's shared, then try again."
        )

        data class UnsupportedStep(val what: String) : ImportError(
            "TreadPod can't run this workout yet: $what."
        )
    }

    const val HOST = "teamapi.coros.com"

    data class ProgramRef(val id: String, val region: String)

    // `globalsharepage.coros.com/share/training/program/<id>/region-<r>-...`
    // or `...?programId=<id>&region=<r>`.
    private val pathPattern = Regex("""program/(\d+)/region-(\d+)""")
    private val queryPattern = Regex("""programId=(\d+)(?:.*?region=(\d+))?""")
    private val urlPattern = Regex("""https?://[^\s"'<>]+""")

    fun programID(inText: String): ProgramRef? {
        pathPattern.find(inText)?.let { match ->
            return ProgramRef(
                id = match.groupValues[1],
                region = match.groupValues.getOrElse(2) { "1" }.ifEmpty { "1" }
            )
        }
        queryPattern.find(inText)?.let { match ->
            return ProgramRef(
                id = match.groupValues[1],
                region = match.groupValues.getOrElse(2) { "1" }.ifEmpty { "1" }
            )
        }
        return null
    }

    fun firstUrl(inText: String): String? = urlPattern.find(inText)?.value

    /**
     * Fetches and converts the workout a link points to, following a short
     * link redirect if needed. Rests without a pace target use [restSpeedKph].
     */
    suspend fun fetch(
        fromText: String,
        restSpeedKph: Double,
        fetchText: suspend (url: String) -> String = ::defaultFetchText,
        fetchFinalUrl: suspend (url: String) -> String = ::defaultFetchFinalUrl
    ): IntervalPlan {
        var program = programID(inText = fromText)
        if (program == null) {
            val url = firstUrl(inText = fromText)
            if (url != null) {
                program = programID(inText = fetchFinalUrl(url))
            }
        }
        val ref = program ?: throw ImportError.NotACorosLink
        return fetch(programID = ref.id, region = ref.region, restSpeedKph = restSpeedKph, fetchText = fetchText)
    }

    /** Fetches a workout by COROS program id, for refreshing an imported workout. */
    suspend fun fetch(
        programID: String,
        region: String,
        restSpeedKph: Double,
        fetchText: suspend (url: String) -> String = ::defaultFetchText
    ): IntervalPlan {
        val url = "https://$HOST/training/program/detail" +
            "?id=$programID&region=$region&supportRestExercise=1"
        val plan = plan(fromJson = fetchText(url), restSpeedKph = restSpeedKph)
        return plan.copy(corosProgramID = programID, corosRegion = region)
    }

    /** Default HTTP fetch with an 8 s timeout, matching the iOS request. */
    private suspend fun defaultFetchText(url: String): String = withContext(Dispatchers.IO) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 8_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/json")
        }
        try {
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    /** Follows HTTP redirects (including HTTP -> HTTPS) to resolve short COROS share links. */
    private suspend fun defaultFetchFinalUrl(url: String): String = withContext(Dispatchers.IO) {
        var currentUrl = url
        repeat(5) {
            val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = false
                requestMethod = "GET"
            }
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location") ?: return@withContext currentUrl
                    currentUrl = URL(URL(currentUrl), location).toString()
                } else {
                    return@withContext connection.url?.toString() ?: currentUrl
                }
            } finally {
                connection.disconnect()
            }
        }
        currentUrl
    }

    // MARK: Converting

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Serializable
    private data class Response(
        val result: String? = null,
        val message: String? = null,
        val data: Program? = null
    )

    @Serializable
    private data class Program(
        val name: String? = null,
        val exercises: List<Exercise>? = null
    )

    @Serializable
    private data class Exercise(
        val id: String? = null,
        val groupId: String? = null,
        val isGroup: Boolean? = null,
        val sortNo: Int? = null,
        val exerciseType: Int? = null,
        val sets: Int? = null,
        val targetType: Int? = null,
        val targetValue: Double? = null,
        val intensityType: Int? = null,
        val intensityValue: Double? = null,
        val intensityValueExtend: Double? = null
    )

    fun plan(fromJson: String, restSpeedKph: Double): IntervalPlan {
        val response = try {
            json.decodeFromString<Response>(fromJson)
        } catch (e: Exception) {
            throw ImportError.NotFound("unreadable response")
        }
        if (response.result != "0000" || response.data == null || response.data.exercises == null) {
            throw ImportError.NotFound(response.message ?: "no workout")
        }
        val program = response.data
        val exercises = program.exercises
        val sorted = exercises.sortedBy { it.sortNo ?: 0 }

        val segments = mutableListOf<IntervalPlan.Segment>()
        for (exercise in sorted) {
            val groupId = exercise.groupId
            if (groupId != null && groupId != "0") continue
            if (exercise.isGroup == true) {
                val children = sorted.filter { it.groupId == exercise.id && it.isGroup != true }
                val steps = children.map { segment(it) }
                repeat(maxOf(exercise.sets ?: 1, 1)) { segments += steps }
            } else {
                val step = segment(exercise)
                repeat(maxOf(exercise.sets ?: 1, 1)) { segments += step }
            }
        }

        if (segments.isEmpty()) throw ImportError.NotFound("no steps")
        val endsWithCoolDown = segments.last().kind == IntervalPlan.Segment.Kind.COOL_DOWN
        return IntervalPlan(
            name = program.name,
            segments = segments,
            finishSpeedKph = if (endsWithCoolDown) null else restSpeedKph,
            restSpeedKph = restSpeedKph
        ).numbered()
    }

    private fun segment(exercise: Exercise): IntervalPlan.Segment {
        val kind = when (exercise.exerciseType) {
            1 -> IntervalPlan.Segment.Kind.WARM_UP
            3 -> IntervalPlan.Segment.Kind.COOL_DOWN
            4 -> IntervalPlan.Segment.Kind.REST
            else -> IntervalPlan.Segment.Kind.WORK
        }
        val value = exercise.targetValue ?: 0.0
        val length = when {
            exercise.targetType == 2 && value > 0 ->
                IntervalPlan.Segment.Length.Seconds(value)

            exercise.targetType == 5 && value > 0 ->
                IntervalPlan.Segment.Length.Meters(value / 100.0)

            exercise.targetType == 1 || exercise.targetType == 0 || exercise.targetType == null ->
                IntervalPlan.Segment.Length.Open

            value == 0.0 -> IntervalPlan.Segment.Length.Open

            else -> throw ImportError.UnsupportedStep("a step of type ${exercise.targetType ?: 0}")
        }
        return IntervalPlan.Segment(kind = kind, length = length, speedKph = speedKph(exercise))
    }

    /**
     * Middle of a pace range as km/h to the nearest 0.1, or null when the
     * step has no pace target. COROS pace is ms/km, so km/h = 3_600_000 / (ms/km).
     */
    private fun speedKph(exercise: Exercise): Double? {
        if (exercise.intensityType != 3) return null
        val low = exercise.intensityValue ?: return null
        if (low <= 0) return null
        val high = exercise.intensityValueExtend?.takeIf { it > 0 } ?: low
        val millisecondsPerKilometer = (low + high) / 2.0
        val kph = 3_600_000.0 / millisecondsPerKilometer
        return round(kph * 10).toLong() / 10.0
    }
}
