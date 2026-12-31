package io.github.jeroenzzx.libratua

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

/**
 * The language of the H59 band, which it shares with the Yawell and Colmi rings. Nothing here touches Bluetooth.
 *
 * Worked out from Gadgetbridge (AGPL-3.0), copyright 2024-2026 Arjan Schrijver and Thomas Kuehne: YawellRingConstants,
 * YawellRingPacketHandler and YawellRingDeviceSupport.
 */
object Band {
    val NAME = Regex("^H59(MAX)?_.*")

    val SERVICE: UUID = UUID.fromString("6e40fff0-b5a3-f393-e0a9-e50e24dcca9e")
    val WRITE: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
    val NOTIFY: UUID = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")

    /** A second door, for answers longer than one packet. */
    val LONG_SERVICE: UUID = UUID.fromString("de5bf728-d711-4e47-af26-65e3012a5dc7")
    val LONG_WRITE: UUID = UUID.fromString("de5bf72a-d711-4e47-af26-65e3012a5dc7")
    val LONG_NOTIFY: UUID = UUID.fromString("de5bf729-d711-4e47-af26-65e3012a5dc7")

    /** How many days back the band still knows. */
    const val DAYS = 7

    private const val READ = 1
    private const val SET = 2

    private fun ByteArray.at(index: Int) = this[index].toInt() and 0xff
    private fun ByteArray.word(index: Int) = at(index) or (at(index + 1) shl 8)

    /** 16 bytes, the last one being the sum of the others. */
    fun packet(vararg contents: Int): ByteArray {
        require(contents.size <= 15)
        val packet = ByteArray(16)
        contents.forEachIndexed { index, value -> packet[index] = value.toByte() }
        packet[15] = contents.sum().toByte()
        return packet
    }

    // What to say ----------------------------------------------------------------------------------------------------

    val HELLO = packet(0x04, 0x02, 0x0a, 'L'.code, 'A'.code)
    val BATTERY = packet(0x03)
    val FIND = packet(0x50, 0x55, 0xaa)
    val LIVE = packet(0x1e, 1)
    val STOP_LIVE = packet(0x1e, 2)
    val STRESS = packet(0x37)

    /** Every number of the date is written as if it were hexadecimal: 24 becomes 0x24. */
    fun clock(now: LocalDateTime) = packet(
        0x01, coded(now.year % 100), coded(now.monthValue), coded(now.dayOfMonth), coded(now.hour), coded(now.minute), coded(now.second),
    )

    private fun coded(number: Int) = number / 10 * 16 + number % 10
    private fun decoded(byte: Int) = (byte shr 4) * 10 + (byte and 15)

    /** For its own sums. The clock is set to 24 hours and distance to metres. */
    fun wearer(sex: Sex, age: Int, heightCm: Int, kg: Int) = packet(
        0x0a, SET, 0, 0, when (sex) { Sex.MALE -> 0; Sex.FEMALE -> 1; Sex.UNSAID -> 2 }, age, heightCm.coerceAtMost(255), kg.coerceAtMost(255),
    )

    fun activity(daysAgo: Int) = packet(0x43, daysAgo, 0x0f, 0x00, 0x5f, 0x01)

    /** It wants the time on the wall in seconds, as if that were the time in Greenwich. */
    fun beats(from: LocalDateTime): ByteArray {
        val seconds = from.toEpochSecond(java.time.ZoneOffset.UTC).toInt()
        return packet(0x15, seconds and 0xff, seconds shr 8 and 0xff, seconds shr 16 and 0xff, seconds shr 24 and 0xff)
    }

    fun variability(daysAgo: Int) = packet(0x39, daysAgo)

    const val SLEEP = 0x27
    const val OXYGEN = 0x2a

    fun long(type: Int) = byteArrayOf(0xbc.toByte(), type.toByte(), 1, 0, 0xff.toByte(), 0, 0xff.toByte())

    // What it measures by itself ------------------------------------------------------------------------------------

    val ASK_HABITS = listOf(packet(0x16, READ), packet(0x36, READ), packet(0x2c, READ), packet(0x38, READ))

    /** Something that was changed is confirmed as well, which is no answer to a question. */
    fun habitDone(packets: List<ByteArray>) = packets.last().at(1) != SET

    /** Null when these are not the answers to [ASK_HABITS]. */
    fun habits(answers: List<ByteArray>): Habits? {
        fun of(command: Int) = answers.find { it.size >= 4 && it.at(0) == command && it.at(1) != SET }
        val heart = of(0x16) ?: return null
        fun on(command: Int) = of(command)?.at(2) == 1
        return Habits(if (heart.at(2) == 1) heart.at(3) else 0, on(0x36), on(0x2c), on(0x38))
    }

    fun set(habits: Habits) = listOf(
        packet(0x16, SET, if (habits.heart > 0) 1 else 2, habits.heart),
        packet(0x36, SET, if (habits.stress) 1 else 0),
        packet(0x2c, SET, if (habits.oxygen) 1 else 0),
        packet(0x38, SET, if (habits.variability) 1 else 0),
    )

    // What it answers ------------------------------------------------------------------------------------------------

    /** The percentage that is left, and whether it is charging. */
    fun battery(packet: ByteArray): Pair<Int, Boolean>? =
        if (packet.size >= 3 && packet.at(0) == 0x03 && packet.at(1) <= 100) packet.at(1) to (packet.at(2) == 1) else null

    fun live(packet: ByteArray): Int? = if (packet.size >= 2 && packet.at(0) == 0x1e) packet.at(1).takeIf { it in 30..230 } else null

    private fun nothing(packet: ByteArray) = packet.at(1) == 0xff

    /** Whether the last packet of what was asked is in. */
    fun activityDone(packets: List<ByteArray>) =
        packets.last().let { nothing(it) || it.at(1) != 0xf0 && it.at(5) >= it.at(6) - 1 }

    fun beatsDone(packets: List<ByteArray>): Boolean {
        val total = packets.find { it.at(1) == 0 }?.at(2) ?: 24
        return packets.last().let { nothing(it) || it.at(1) >= total - 1 }
    }

    fun halfHoursDone(packets: List<ByteArray>) = packets.last().let { nothing(it) || it.at(1) >= 4 }

    /** Steps and metres of each quarter of an hour, with the date that the band gives them. */
    fun activity(packets: List<ByteArray>): List<BandDay> = packets
        .filter { it.size == 16 && !nothing(it) && it.at(1) != 0xf0 && it.at(4) < 96 }
        .mapNotNull { packet ->
            val date = try {
                LocalDate.of(2000 + decoded(packet.at(1)), decoded(packet.at(2)), decoded(packet.at(3)))
            } catch (_: java.time.DateTimeException) {
                return@mapNotNull null
            }
            Triple(date, packet.at(4), packet)
        }
        .groupBy { it.first }.map { (date, some) ->
            BandDay(date, steps = some.associate { it.second to it.third.word(9) }, metres = some.associate { it.second to it.third.word(11) })
        }

    /** Beats per minute, by the minute of the day. There is a place for every five minutes. */
    fun beats(packets: List<ByteArray>) = places(packets, first = 6, every = 5) { it in 30..230 }

    /** Stress or variability, by the minute of the day. There is a place for every half hour. */
    fun halfHours(packets: List<ByteArray>) = places(packets, first = 3, every = 30) { it > 0 }

    /** The first packet with values has something else in front of them, up to [first]. The last byte is only a sum. */
    private fun places(packets: List<ByteArray>, first: Int, every: Int, good: (Int) -> Boolean): Map<Int, Int> = buildMap {
        packets.filter { it.size == 16 && it.at(1) in 1..0xfe }.forEach { packet ->
            val number = packet.at(1)
            val start = if (number == 1) first else 2
            val before = if (number == 1) 0 else 15 - first + (number - 2) * 13
            for (index in start..14) {
                val minute = (before + index - start) * every
                if (minute < 1440 && good(packet.at(index))) put(minute, packet.at(index))
            }
        }
    }

    /** How long the long answer that starts with [packet] will be, or null when it is not one. */
    fun size(packet: ByteArray): Int? = if (packet.size >= 4 && packet.at(0) == 0xbc) packet.word(2) + 6 else null
    fun type(answer: ByteArray) = answer.at(1)

    /** Per day its distance to today, and then lowest and highest for each hour. */
    fun oxygen(answer: ByteArray, today: LocalDate): List<BandDay> = (6..answer.size - 49 step 49).map { start ->
        BandDay(
            today.minusDays(answer.at(start).toLong()),
            oxygen = buildMap {
                for (hour in 0..23) {
                    val low = answer.at(start + 1 + 2 * hour)
                    val high = answer.at(start + 2 + 2 * hour)
                    if (low in 60..100 && high in 60..100) put(hour * 60, (low + high + 1) / 2)
                }
            },
        )
    }

    /** Each night has its distance to today, its length in bytes, the minutes it began and ended, and then its phases. */
    fun sleep(answer: ByteArray, today: LocalDate, zone: ZoneId): List<BandDay> {
        if (answer.size < 7) return emptyList()
        val found = mutableListOf<Pair<LocalDate, Slept>>()
        var at = 7
        repeat(answer.at(6)) {
            if (at + 6 > answer.size) return@repeat
            val date = today.minusDays(answer.at(at).toLong())
            val next = at + 2 + answer.at(at + 1)
            val began = answer.word(at + 2)
            val ended = answer.word(at + 4)
            if (next <= answer.size && began < 1440 && ended < 1440 && began != ended) {
                // Later than it ended means that it was the evening before.
                val from = moment(if (began > ended) date.minusDays(1) else date, began, zone)
                val to = moment(date, ended, zone)
                var now = from
                val stages = (at + 6..next - 2 step 2).mapNotNull { index ->
                    val start = now
                    now += answer.at(index + 1) * 60_000L
                    val phase = when (answer.at(index)) {
                        2 -> Phase.LIGHT
                        3 -> Phase.DEEP
                        4 -> Phase.REM
                        5 -> Phase.AWAKE
                        else -> return@mapNotNull null
                    }
                    Stage(start, minOf(now, to), phase).takeIf { it.to > it.from }
                }
                found += date to Slept(BandDay.APP, from, to, stages)
            }
            at = next
        }
        return found.groupBy({ it.first }, { it.second }).map { (date, sleeps) -> BandDay(date, sleeps = sleeps) }
    }
}

/** What the band measures by itself. [heart] is every so many minutes, 0 for never. */
data class Habits(val heart: Int, val stress: Boolean, val oxygen: Boolean, val variability: Boolean) {
    val everything get() = heart > 0 && stress && oxygen && variability
}

fun moment(date: LocalDate, minute: Int, zone: ZoneId): Long =
    date.atTime(minute / 60, minute % 60).atZone(zone).toInstant().toEpochMilli()

/**
 * What the band measured on a day. Steps and metres go by the quarter of an hour, everything else by the minute of the day at
 * which it was measured. Sleep belongs to the day of waking up.
 */
data class BandDay(
    val date: LocalDate, val steps: Map<Int, Int> = emptyMap(), val metres: Map<Int, Int> = emptyMap(),
    val beats: Map<Int, Int> = emptyMap(), val oxygen: Map<Int, Int> = emptyMap(), val stress: Map<Int, Int> = emptyMap(),
    val variability: Map<Int, Int> = emptyMap(), val sleeps: List<Slept> = emptyList(),
) {
    /** The band forgets after a week, so what it told before stays. */
    fun over(old: BandDay?) = if (old == null) this else BandDay(
        date, old.steps + steps, old.metres + metres, old.beats + beats, old.oxygen + oxygen, old.stress + stress,
        old.variability + variability, sleeps.ifEmpty { old.sleeps },
    )

    /** A place that was not filled yet can still hold what was measured at that hour on an earlier day. */
    fun before(minute: Int) = copy(
        steps = steps.filterKeys { it * 15 <= minute }, metres = metres.filterKeys { it * 15 <= minute },
        beats = beats.filterKeys { it <= minute }, oxygen = oxygen.filterKeys { it <= minute },
        stress = stress.filterKeys { it <= minute }, variability = variability.filterKeys { it <= minute },
    )

    fun toJson(): JSONObject {
        fun flat(some: Map<Int, Int>) = JSONArray(some.flatMap { listOf(it.key, it.value) })
        return JSONObject().put("date", "$date").put("steps", flat(steps)).put("metres", flat(metres)).put("beats", flat(beats))
            .put("oxygen", flat(oxygen)).put("stress", flat(stress)).put("variability", flat(variability))
            .put("sleeps", JSONArray(sleeps.map { slept ->
                JSONArray(listOf(slept.from, slept.to) + slept.stages.flatMap { listOf(it.from, it.to, it.phase.ordinal.toLong()) })
            }))
    }

    companion object {
        /** Stands for the band where otherwise the name of an app would be. */
        const val APP = "band"

        fun from(json: JSONObject): BandDay {
            fun map(name: String) = json.getJSONArray(name).let { all ->
                (0 until all.length() step 2).associate { all.getInt(it) to all.getInt(it + 1) }
            }
            val sleeps = json.getJSONArray("sleeps")
            return BandDay(
                LocalDate.parse(json.getString("date")), map("steps"), map("metres"), map("beats"), map("oxygen"), map("stress"),
                map("variability"),
                List(sleeps.length()) { index ->
                    val numbers = sleeps.getJSONArray(index).let { all -> List(all.length()) { all.getLong(it) } }
                    Slept(APP, numbers[0], numbers[1], numbers.drop(2).chunked(3) { (from, to, phase) -> Stage(from, to, Phase.entries[phase.toInt()]) })
                },
            )
        }
    }
}

/** What the band says about [date], for which it also looks at the evening before. */
fun dayOf(all: Map<LocalDate, BandDay>, date: LocalDate, zone: ZoneId): Day? {
    val own = all[date] ?: return null
    val eve = all[date.minusDays(1)]
    val night = nights(own.sleeps, zone)[date]
    fun measured(of: (BandDay) -> Map<Int, Int>): List<Pair<Long, Int>> {
        fun list(day: BandDay?) = day?.let(of).orEmpty().map { (minute, value) -> moment(day!!.date, minute, zone) to value }
        return list(own) + if (night == null) emptyList() else list(eve).filter { it.first >= night.from }
    }
    fun calmest(of: (BandDay) -> Map<Int, Int>) = calm(measured(of).map { it.first to it.second.toDouble() }, night)
    val resting = restingFrom(measured { it.beats }, night)
    return Day(
        date, own.steps.values.sum().takeIf { own.steps.isNotEmpty() }, own.metres.values.sum().takeIf { own.metres.isNotEmpty() },
        night = night, resting = resting, restingIsGuess = resting != null, variability = calmest { it.variability },
        oxygen = calmest { it.oxygen }, lowest = own.beats.values.minOrNull(), highest = own.beats.values.maxOrNull(),
        stress = own.stress.values.takeIf { it.isNotEmpty() }?.average(),
    ).takeIf { !it.isEmpty }
}
