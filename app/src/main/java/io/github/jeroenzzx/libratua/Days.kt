package io.github.jeroenzzx.libratua

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

enum class Phase { AWAKE, REM, LIGHT, DEEP, ASLEEP }

/** Part of a night, in milliseconds. */
data class Stage(val from: Long, val to: Long, val phase: Phase) {
    val minutes get() = (to - from) / 60_000.0
}

/** A night as one app stored it. Without [stages] all of it counts as sleep. */
data class Slept(val app: String, val from: Long, val to: Long, val stages: List<Stage>)

/** Sleep of a day, in minutes. [from], [to] and [stages] are of the longest stretch, the rest includes naps. */
data class Night(
    val from: Long, val to: Long, val asleep: Int, val awake: Int? = null, val deep: Int? = null, val rem: Int? = null,
    val stages: List<Stage> = emptyList(),
)

/** What is known of a day. A night belongs to the day of waking up. */
data class Day(
    val date: LocalDate,
    val steps: Int? = null,
    val metres: Int? = null,
    val activeKcal: Int? = null,
    val night: Night? = null,
    val resting: Int? = null,
    /** No app gave a resting heart rate, so it was taken from the calmest part of the night. */
    val restingIsGuess: Boolean = false,
    val variability: Double? = null,
    val oxygen: Double? = null,
    val breathing: Double? = null,
    /** How much warmer the skin was than usual, in degrees. */
    val skin: Double? = null,
    val lowest: Int? = null,
    val highest: Int? = null,
    /** From 1 to 99, as the band sees it. */
    val stress: Double? = null,
) {
    val isEmpty get() = this == Day(date)

    /** What was known already stays when it is no longer in Health Connect. */
    fun over(old: Day?): Day = if (old == null) this else Day(
        date, steps ?: old.steps, metres ?: old.metres, activeKcal ?: old.activeKcal, night ?: old.night,
        resting ?: old.resting, if (resting != null) restingIsGuess else old.restingIsGuess,
        variability ?: old.variability, oxygen ?: old.oxygen, breathing ?: old.breathing, skin ?: old.skin,
        lowest ?: old.lowest, highest ?: old.highest, stress ?: old.stress,
    )

    /**
     * Together with what the own [band] says. That one decides, so days can be compared with each other, except where counting
     * is concerned: a phone may have counted while the band lay on its charger.
     */
    fun with(band: Day?): Day = if (band == null) this else band.over(this).copy(
        steps = most(steps, band.steps), metres = most(metres, band.metres), highest = most(highest, band.highest),
        lowest = listOfNotNull(lowest, band.lowest).minOrNull(),
    )
}

private fun most(one: Int?, other: Int?) = listOfNotNull(one, other).maxOrNull()

/** A workout from Salustua or another app. */
data class Training(
    val id: String, val app: String, val type: Int, val title: String?, val from: Long, val to: Long,
    val kcal: Int? = null, val metres: Int? = null, val heart: Int? = null, val highest: Int? = null,
) {
    val minutes get() = ((to - from) / 60_000.0).roundToInt()
    fun day(zone: ZoneId): LocalDate = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
}

/** Begins the name of a workout that came out of a backup. Health Connect on this phone may never have had it. */
const val RESTORED = "restored-"

/**
 * Those of [here] since [from] that were deleted in Health Connect, going by what was [found] there. One out of a backup only
 * goes when the workout itself turns up.
 */
fun goneTrainings(here: Collection<Training>, found: List<Training>, from: Long): Set<String> {
    val ids = found.mapTo(HashSet()) { it.id }
    val same = found.mapTo(HashSet()) { it.app to it.from }
    return here.filter { it.from >= from && if (it.id.startsWith(RESTORED)) it.app to it.from in same else it.id !in ids }.mapTo(HashSet()) { it.id }
}

private const val SHORT_BREAK = 90 * 60_000L

/**
 * The night for each day of waking up. When two apps saw the same night only one counts: the one that knows about phases, or
 * else the one with the most sleep. Stretches with a short break between them are one night.
 */
fun nights(all: List<Slept>, zone: ZoneId): Map<LocalDate, Night> = all.filter { it.to > it.from }
    .groupBy { Instant.ofEpochMilli(it.to).atZone(zone).toLocalDate() }
    .mapValues { (_, sameDay) ->
        sameDay.groupBy { it.app }.values.map(::night)
            .maxWith(compareBy<Night> { it.stages.isNotEmpty() }.thenBy { it.asleep })
    }

private fun night(parts: List<Slept>): Night {
    val stretches = mutableListOf<MutableList<Slept>>()
    parts.sortedBy { it.from }.forEach { part ->
        val last = stretches.lastOrNull()
        if (last != null && part.from - last.maxOf { it.to } < SHORT_BREAK) last += part else stretches += mutableListOf(part)
    }
    val main = stretches.maxBy { it.maxOf(Slept::to) - it.first().from }
    fun stagesOf(part: Slept) = part.stages.ifEmpty { listOf(Stage(part.from, part.to, Phase.ASLEEP)) }
    val every = parts.flatMap(::stagesOf)
    fun minutes(vararg phases: Phase) = every.filter { it.phase in phases }.sumOf { it.minutes }.roundToInt()
    val known = parts.any { part -> part.stages.any { it.phase != Phase.ASLEEP } }
    return Night(
        main.first().from, main.maxOf { it.to }, minutes(Phase.REM, Phase.LIGHT, Phase.DEEP, Phase.ASLEEP),
        if (known) minutes(Phase.AWAKE) else null,
        if (known) minutes(Phase.DEEP) else null,
        if (known) minutes(Phase.REM) else null,
        if (known) main.flatMap(::stagesOf).sortedBy { it.from } else emptyList(),
    )
}

/** The average of what was measured during the night, or of the whole day when nothing was. */
fun calm(measured: List<Pair<Long, Double>>, night: Night?): Double? {
    val asleep = if (night == null) emptyList() else measured.filter { it.first in night.from..night.to }
    return asleep.ifEmpty { measured }.map { it.second }.takeIf { it.isNotEmpty() }?.average()
}

/** The heart rate that a tenth of the night stayed under. Too few measurements say nothing. */
fun restingFrom(beats: List<Pair<Long, Int>>, night: Night?): Int? {
    if (night == null) return null
    val asleep = beats.filter { it.first in night.from..night.to }.map { it.second }.sorted()
    return if (asleep.size < 10) null else asleep[asleep.size / 10]
}

// Keeping it ---------------------------------------------------------------------------------------------------------

private fun JSONObject.int(name: String) = if (has(name)) getInt(name) else null
private fun JSONObject.number(name: String) = if (has(name)) getDouble(name) else null
private fun JSONObject.text(name: String) = if (has(name)) getString(name) else null

fun Day.toJson(): JSONObject = JSONObject().put("date", date.toString()).putOpt("steps", steps).putOpt("metres", metres)
    .putOpt("activeKcal", activeKcal).putOpt("resting", resting).putOpt("variability", variability)
    .putOpt("oxygen", oxygen).putOpt("breathing", breathing).putOpt("skin", skin).putOpt("lowest", lowest)
    .putOpt("highest", highest).putOpt("guess", true.takeIf { restingIsGuess }).putOpt("night", night?.toJson())
    .putOpt("stress", stress)

fun dayFrom(json: JSONObject) = json.run {
    Day(
        LocalDate.parse(getString("date")), int("steps"), int("metres"), int("activeKcal"),
        optJSONObject("night")?.let(::nightFrom), int("resting"), optBoolean("guess"), number("variability"),
        number("oxygen"), number("breathing"), number("skin"), int("lowest"), int("highest"),
        number("stress"),
    )
}

private fun Night.toJson() = JSONObject().put("from", from).put("to", to).put("asleep", asleep).putOpt("awake", awake)
    .putOpt("deep", deep).putOpt("rem", rem)
    .put("stages", JSONArray(stages.flatMap { listOf(it.from, it.to, it.phase.ordinal.toLong()) }))

private fun nightFrom(json: JSONObject) = json.run {
    val numbers = optJSONArray("stages")?.let { all -> List(all.length()) { all.getLong(it) } }.orEmpty()
    Night(
        getLong("from"), getLong("to"), getInt("asleep"), int("awake"), int("deep"), int("rem"),
        numbers.chunked(3) { (from, to, phase) -> Stage(from, to, Phase.entries[phase.toInt()]) },
    )
}

fun Training.toJson(): JSONObject = JSONObject().put("id", id).put("app", app).put("type", type).putOpt("title", title)
    .put("from", from).put("to", to).putOpt("kcal", kcal).putOpt("metres", metres).putOpt("heart", heart)
    .putOpt("highest", highest)

fun trainingFrom(json: JSONObject) = json.run {
    Training(
        getString("id"), getString("app"), getInt("type"), text("title"), getLong("from"), getLong("to"),
        int("kcal"), int("metres"), int("heart"), int("highest"),
    )
}

/**
 * Something on the scale. [at] is when the phone heard it, in milliseconds. [kg] is what the scale said, of which [clothes]
 * is not the body. [fat] is only there when another app measured it, and [from] is that app.
 */
data class Weighing(
    val at: Long, val kg: Double, val ohm: Int? = null, val clothes: Double = 0.0, val fat: Double? = null,
    val from: String? = null, val inHealth: Boolean = false,
) {
    val net get() = kg - clothes

    fun toJson(): JSONObject = JSONObject().put("at", at).put("kg", kg).putOpt("ohm", ohm).put("clothes", clothes)
        .putOpt("fat", fat).putOpt("from", from).put("inHealth", inHealth)

    companion object {
        fun from(json: JSONObject) = json.run {
            Weighing(
                getLong("at"), getDouble("kg"), int("ohm"), optDouble("clothes", 0.0), number("fat"), text("from"),
                optBoolean("inHealth"),
            )
        }
    }
}

/** Those of [found] in other apps that are not here yet, also not under another name. */
fun newWeighings(here: List<Weighing>, found: List<Weighing>, removed: Set<Long>): List<Weighing> = found.filter { new ->
    new.at !in removed && here.none { kotlin.math.abs(it.at - new.at) < 120_000 && kotlin.math.abs(it.net - new.kg) < 0.3 || it.at == new.at }
}
