package io.github.jeroenzzx.libratua

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToLong
import kotlin.math.sign

enum class Sex(val title: Int) { MALE(R.string.male), FEMALE(R.string.female), UNSAID(R.string.unsaid) }

/** Who it is about, and what they aim for. Minutes for sleep. */
data class Profile(
    val heightCm: Int? = null, val birthYear: Int? = null, val sex: Sex = Sex.UNSAID, val weightGoal: Double? = null,
    val stepGoal: Int = 8000, val sleepGoal: Int = 450, val clothes: Double = 1.0,
) {
    /** Whether fat and the like can be estimated. */
    val complete get() = heightCm != null && birthYear != null && sex != Sex.UNSAID

    fun toJson(): JSONObject = JSONObject().putOpt("heightCm", heightCm).putOpt("birthYear", birthYear).put("sex", sex.name)
        .putOpt("weightGoal", weightGoal).put("stepGoal", stepGoal).put("sleepGoal", sleepGoal).put("clothes", clothes)

    companion object {
        fun from(json: JSONObject) = json.run {
            val usual = Profile()
            Profile(
                if (has("heightCm")) getInt("heightCm") else null, if (has("birthYear")) getInt("birthYear") else null,
                Sex.entries.find { it.name == optString("sex") } ?: Sex.UNSAID,
                if (has("weightGoal")) getDouble("weightGoal") else null,
                optInt("stepGoal", usual.stepGoal), optInt("sleepGoal", usual.sleepGoal), optDouble("clothes", usual.clothes),
            )
        }
    }
}

fun bmi(kg: Double, heightCm: Int) = kg / (heightCm / 100.0 * (heightCm / 100.0))

/** Estimates from weight and resistance. Fat, muscle and water are percentages, [bone] is in kilos. */
data class Body(
    val fat: Double, val muscle: Double, val water: Double, val bone: Double, val visceral: Double,
    /** What a day of lying still takes, in kilocalories. */
    val rest: Int,
)

/**
 * After MiScaleLib of openScale, copyright 2025 olie.xdev, GPL 3 or later, which is based on
 * github.com/prototux/MIBCS-reverse-engineering. Muscle follows Janssen (2000), energy at rest Mifflin and St Jeor (1990).
 * Null when something is missing or the outcome is beyond what a body can be.
 */
fun bodyOf(weighing: Weighing, profile: Profile, zone: ZoneId): Body? {
    val ohm = weighing.ohm ?: return null
    if (!profile.complete) return null
    val man = profile.sex == Sex.MALE
    val kg = weighing.net
    val height = profile.heightCm!!.toDouble()
    val age = Instant.ofEpochMilli(weighing.at).atZone(zone).year - profile.birthYear!!
    if (kg < 20 || age !in 10..110) return null

    val lean = height * 9.058 / 100 * (height / 100) + kg * 0.32 + 12.226 - ohm * 0.0068 - age * 0.0542
    val less = if (man) 0.8 else if (age <= 49) 9.25 else 7.25
    val tall = if (height > 160) 1.03 else 1.0
    val factor = when {
        man -> if (kg < 61) 0.98 else 1.0
        kg > 60 -> 0.96 * tall
        kg < 50 -> 1.02 * tall
        else -> 1.0
    }
    val fat = (1 - (lean - less) * factor / kg) * 100
    if (fat !in 3.0..63.0) return null

    val muscle = (0.401 * height * height / ohm + (if (man) 3.825 else 0.0) - 0.071 * age + 5.102) / kg * 100
    val water = ((100 - fat) * 0.7).let { it * if (it < 50) 1.02 else 0.98 }
    val bone = (lean * 0.05158 - if (man) 0.18016894 else 0.245691014).let { if (it > 2.2) it + 0.1 else it - 0.1 }
    val visceral = if (man) {
        if (height < kg * 1.6) kg * 305 / (height * height * 0.0826 - height * 0.4 + 48) - 2.9 + age * 0.15
        else kg * (0.765 - height * 0.0015) - height * 0.143 + age * 0.15 - 5
    } else {
        if (kg > height * 0.5 - 13) kg * 500 / (height * 1.45 + height * height * 0.1158 - 120) - 6 + age * 0.07
        else kg * (0.691 - height * 0.0048) - height * 0.027 + age * 0.07 - age
    }
    val rest = 10 * kg + 6.25 * height - 5 * age + if (man) 5 else -161
    return Body(fat, muscle.coerceIn(10.0, 60.0), water, bone, visceral.coerceIn(1.0, 50.0), rest.toInt())
}

// The line through the weighings ------------------------------------------------------------------------------------

private const val DAY = 86_400_000.0

data class Dot(val at: Long, val kg: Double)

/** Weight without the ups and downs of water and meals: each weighing pulls the line along, the more so after a gap. */
fun trend(weighings: List<Weighing>): List<Dot> {
    var last: Dot? = null
    return weighings.sortedBy { it.at }.map { weighing ->
        val before = last
        val pull = if (before == null) 1.0 else maxOf(1 - exp(-(weighing.at - before.at) / DAY / 7), 0.05)
        val kg = if (before == null) weighing.net else before.kg + (weighing.net - before.kg) * pull
        Dot(weighing.at, kg).also { last = it }
    }
}

/** Kilos a week over the last four weeks, by the straight line that fits best. Null with too little to go on. */
fun pace(weighings: List<Weighing>, now: Long): Double? {
    val recent = weighings.filter { now - it.at <= 28 * DAY }
    if (recent.size < 3 || (recent.maxOf { it.at } - recent.minOf { it.at }) < 7 * DAY) return null
    val days = recent.map { (it.at - now) / DAY }
    val middle = days.average()
    val kg = recent.map { it.net }.average()
    return recent.indices.sumOf { (days[it] - middle) * (recent[it].net - kg) } / days.sumOf { (it - middle) * (it - middle) } * 7
}

sealed interface Outlook {
    data object Reached : Outlook
    data class On(val date: LocalDate) : Outlook
    /** Standing still, or going the other way. */
    data object NotLikeThis : Outlook
}

/** When the goal is reached at this [pace]. */
fun outlook(now: Double, goal: Double, pace: Double?, today: LocalDate): Outlook? {
    val left = goal - now
    if (abs(left) < 0.3) return Outlook.Reached
    if (pace == null) return null
    val weeks = left / pace
    return if (abs(pace) < 0.05 || pace.sign != left.sign || weeks > 104) Outlook.NotLikeThis
    else Outlook.On(today.plusDays((weeks * 7).roundToLong()))
}

/** Whether this is most likely the owner of the phone and not someone else in the house. */
fun isOwner(kg: Double, before: List<Weighing>, now: Long): Boolean {
    val last = trend(before).lastOrNull() ?: return false
    return now - last.at < 60 * DAY && abs(kg - last.kg) <= 3
}
