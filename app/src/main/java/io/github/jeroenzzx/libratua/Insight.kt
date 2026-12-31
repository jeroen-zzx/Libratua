package io.github.jeroenzzx.libratua

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Part of a score: [points] out of a hundred, counting for [weight]. */
data class Part(val title: Int, val points: Int, val weight: Int)

data class Score(val parts: List<Part>) {
    val total get() = (parts.sumOf { it.points * it.weight } / parts.sumOf { it.weight }.toDouble()).roundToInt()
}

/** A hundred at [good], nothing at [bad], and a straight line between them. */
private fun between(bad: Double, good: Double, value: Double) = ((value - bad) / (good - bad) * 100).roundToInt().coerceIn(0, 100)

private fun List<Double>.median() = sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }

/** Minutes from noon to going to sleep, so that before and after midnight are near each other. */
fun bedtime(night: Night, zone: ZoneId): Int {
    val time = Instant.ofEpochMilli(night.from).atZone(zone)
    return Math.floorMod(time.hour * 60 + time.minute - 720, 1440)
}

/** When someone usually goes to sleep, after at least five of the last fourteen nights before [date]. */
fun usualBedtime(days: Map<LocalDate, Day>, date: LocalDate, zone: ZoneId): Int? =
    (1L..14).mapNotNull { days[date.minusDays(it)]?.night }.map { bedtime(it, zone).toDouble() }
        .takeIf { it.size >= 5 }?.median()?.roundToInt()

/** How good a night was. What the band did not tell is left out of it. */
fun sleepScore(days: Map<LocalDate, Day>, date: LocalDate, goal: Int, zone: ZoneId): Score? {
    val night = days[date]?.night ?: return null
    if (night.asleep <= 0) return null
    return Score(
        buildList {
            add(Part(R.string.part_duration, between(0.4, 1.0, night.asleep / goal.toDouble()), 50))
            usualBedtime(days, date, zone)?.let {
                add(Part(R.string.part_rhythm, between(150.0, 30.0, abs(bedtime(night, zone) - it).toDouble()), 20))
            }
            if (night.deep != null && night.rem != null) {
                add(Part(R.string.part_deep, between(0.1, 0.35, (night.deep + night.rem) / night.asleep.toDouble()), 20))
            }
            if (night.awake != null) {
                add(Part(R.string.part_calm, between(0.25, 0.05, night.awake / (night.awake + night.asleep).toDouble()), 10))
            }
        },
    )
}

/** Minutes short of the goal over the nights that are known in the week up to [date]. Sleeping in makes up for it. */
fun sleepDebt(days: Map<LocalDate, Day>, date: LocalDate, goal: Int): Int? =
    (0L..6).mapNotNull { days[date.minusDays(it)]?.night }.takeIf { it.size >= 3 }
        ?.sumOf { goal - it.asleep }?.coerceAtLeast(0)

/** Days to know before something is compared with what is usual. */
const val ENOUGH = 7

/** How far [value] is from what is usual, counted in the usual spread, which is at least [least]. */
private fun distance(value: Double, usual: List<Double>, least: Double): Double? {
    if (usual.size < ENOUGH) return null
    val mean = usual.average()
    return (value - mean) / maxOf(sqrt(usual.sumOf { (it - mean) * (it - mean) } / (usual.size - 1)), least)
}

/**
 * How well someone recovered, against their own last four weeks: 75 is as usual. It takes a night and at least one of the two
 * signals of the heart.
 */
fun recovery(days: Map<LocalDate, Day>, date: LocalDate, goal: Int, zone: ZoneId): Score? {
    val day = days[date] ?: return null
    val sleep = sleepScore(days, date, goal, zone) ?: return null
    val before = (1L..28).mapNotNull { days[date.minusDays(it)] }
    fun points(distance: Double) = (75 + 25 * distance).roundToInt().coerceIn(0, 100)
    val heart = buildList {
        // The logarithm, because this one is spread unevenly.
        day.variability?.takeIf { it > 0 }?.let { now ->
            distance(ln(now), before.mapNotNull { it.variability }.filter { it > 0 }.map(::ln), 0.08)
        }?.let { add(Part(R.string.variability, points(it), 40)) }
        day.resting?.let { now -> distance(now.toDouble(), before.mapNotNull { it.resting?.toDouble() }, 1.5) }
            ?.let { add(Part(R.string.resting_heart_rate, points(-it), 25)) }
    }
    return if (heart.isEmpty()) null else Score(heart + Part(R.string.sleep, sleep.total, 35))
}

// What is usual -------------------------------------------------------------------------------------------------------

/** Something that is measured every day. [night] belongs to the night before, so today counts. */
enum class Metric(val title: Int, val night: Boolean, val decimals: Int, val value: (Day) -> Double?) {
    STEPS(R.string.steps, false, 0, { it.steps?.toDouble() }),
    ACTIVE(R.string.active_calories, false, 0, { it.activeKcal?.toDouble() }),
    SLEEP(R.string.sleep, true, 0, { it.night?.asleep?.toDouble() }),
    RESTING(R.string.resting_heart_rate, true, 0, { it.resting?.toDouble() }),
    VARIABILITY(R.string.variability, true, 0, { it.variability }),
    OXYGEN(R.string.oxygen, true, 0, { it.oxygen }),
    BREATHING(R.string.breathing, true, 1, { it.breathing }),
    SKIN(R.string.skin_temperature, true, 1, { it.skin }),
    STRESS(R.string.stress, false, 0, { it.stress }),
}

/** A signal of the body on one day, with the range it usually stays in, or null when that is not known yet. */
data class Vital(val metric: Metric, val now: Double, val usual: ClosedFloatingPointRange<Double>?) {
    /** Less oxygen matters, more does not. */
    val outside get() = usual != null && (now < usual.start || metric != Metric.OXYGEN && now > usual.endInclusive)
}

/** The least width of what is usual, to each side. */
private val WATCHED = mapOf(
    Metric.RESTING to 3.0, Metric.VARIABILITY to 8.0, Metric.OXYGEN to 2.0, Metric.BREATHING to 1.5, Metric.SKIN to 0.5,
)

/** Built on the middle value, so one strange day does not stretch what is usual. */
fun usual(values: List<Double>, least: Double): ClosedFloatingPointRange<Double>? {
    if (values.size < ENOUGH) return null
    val middle = values.median()
    val reach = maxOf(2 * 1.4826 * values.map { abs(it - middle) }.median(), least)
    return middle - reach..middle + reach
}

fun vitals(days: Map<LocalDate, Day>, date: LocalDate): List<Vital> = WATCHED.mapNotNull { (metric, least) ->
    val now = days[date]?.let(metric.value) ?: return@mapNotNull null
    Vital(metric, now, usual((1L..28).mapNotNull { days[date.minusDays(it)]?.let(metric.value) }, least))
}

// Looking back --------------------------------------------------------------------------------------------------------

/** The average of a stretch of days against the stretch before it. */
data class Change(val metric: Metric, val now: Double, val before: Double?)

data class Report(
    val changes: List<Change>, val minutes: Int, val minutesBefore: Int, val trainings: Int, val kg: Double?, val kgChange: Double?,
)

/** The last [length] days against as many before. Today is left out where it is not over yet. */
fun report(
    days: Map<LocalDate, Day>, trainings: List<Training>, weighings: List<Weighing>, today: LocalDate, length: Int, zone: ZoneId,
): Report {
    fun average(metric: Metric, skip: Int): Double? {
        val last = if (metric.night) today else today.minusDays(1)
        val values = (0L until length).mapNotNull { days[last.minusDays(it + skip)]?.let(metric.value) }
        return if (values.size * 2 < length.coerceAtMost(14)) null else values.average()
    }
    fun during(skip: Int) = trainings.filter { it.day(zone) in today.minusDays(length + skip - 1L)..today.minusDays(skip.toLong()) }
    val line = trend(weighings)
    val start = today.minusDays(length - 1L).atStartOfDay(zone).toInstant().toEpochMilli()
    val kg = line.lastOrNull()?.takeIf { it.at >= start }?.kg
    val kgBefore = line.lastOrNull { it.at < start }?.kg
    val now = during(0)
    return Report(
        Metric.entries.mapNotNull { metric -> average(metric, 0)?.let { Change(metric, it, average(metric, length)) } },
        now.sumOf { it.minutes }, during(length).sumOf { it.minutes }, now.size,
        kg, if (kg != null && kgBefore != null) kg - kgBefore else null,
    )
}
