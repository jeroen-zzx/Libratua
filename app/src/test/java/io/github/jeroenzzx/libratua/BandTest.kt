package io.github.jeroenzzx.libratua

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Packets as Gadgetbridge describes them, with made up numbers. */
class BandTest {
    private val zone = ZoneId.of("Europe/Amsterdam")
    private val today = LocalDate.of(2026, 5, 20)

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    private fun at(date: LocalDate, hour: Int, minute: Int = 0) = moment(date, hour * 60 + minute, zone)

    @Test
    fun `a packet is 16 bytes and ends with their sum`() {
        assertArrayEquals(bytes(0x1e, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x1f), Band.LIVE)
    }

    @Test
    fun `the clock is written as if it were hexadecimal`() {
        val packet = Band.clock(LocalDateTime.of(2026, 12, 31, 23, 59, 8))
        assertArrayEquals(bytes(0x01, 0x26, 0x12, 0x31, 0x23, 0x59, 0x08), packet.copyOf(7))
    }

    @Test
    fun `heart rate is asked for with the time on the wall`() {
        // 2024-08-18 00:00 as seconds, whatever the time zone.
        assertArrayEquals(bytes(0x15, 0x80, 0x39, 0xc1, 0x66), Band.beats(LocalDateTime.of(2024, 8, 18, 0, 0)).copyOf(5))
    }

    @Test
    fun `steps come by the quarter`() {
        val packets = listOf(
            Band.packet(0x43, 0xf0, 2, 1),
            Band.packet(0x43, 0x26, 0x05, 0x20, 32, 0, 2, 10, 0, 0x2c, 0x01, 200, 0),
            Band.packet(0x43, 0x26, 0x05, 0x20, 33, 1, 2, 10, 0, 100, 0, 70, 0),
        )
        assertFalse(Band.activityDone(packets.take(1)))
        assertFalse(Band.activityDone(packets.take(2)))
        assertTrue(Band.activityDone(packets))
        assertEquals(listOf(BandDay(today, mapOf(32 to 300, 33 to 100), mapOf(32 to 200, 33 to 70))), Band.activity(packets))
        val nothing = listOf(Band.packet(0x43, 0xff))
        assertTrue(Band.activityDone(nothing))
        assertTrue(Band.activity(nothing).isEmpty())
    }

    @Test
    fun `heart rate has a place for every five minutes`() {
        val first = Band.packet(0x15, 1, 0, 0, 0, 0, 60, 61, 0, 0, 0, 0, 0, 0, 62)
        val second = Band.packet(0x15, 2, 63, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 64)
        val packets = listOf(Band.packet(0x15, 0, 24, 5), first, second)
        assertEquals(mapOf(0 to 60, 5 to 61, 40 to 62, 45 to 63, 105 to 64), Band.beats(packets))
        assertFalse(Band.beatsDone(packets))
        assertTrue(Band.beatsDone(packets + Band.packet(0x15, 23)))
        // The day ends within the last packet.
        assertEquals(setOf(1435), Band.beats(listOf(Band.packet(0x15, 23, 0, 0, 0, 0, 0, 70, 71, 72))).keys)
    }

    @Test
    fun `stress and variability have a place for every half hour`() {
        val packets = listOf(
            Band.packet(0x39, 0, 5, 30), Band.packet(0x39, 1, 9, 40, 41), Band.packet(0x39, 2, 42), Band.packet(0x39, 4, 0, 0, 0, 0, 0, 0, 0, 0, 0, 43, 44),
        )
        assertEquals(mapOf(0 to 40, 30 to 41, 360 to 42, 1410 to 43), Band.halfHours(packets))
        assertFalse(Band.halfHoursDone(packets.take(3)))
        assertTrue(Band.halfHoursDone(packets))
    }

    private fun long(type: Int, vararg contents: Int) = bytes(0xbc, type, contents.size and 0xff, contents.size shr 8, 0, 0, *contents)

    @Test
    fun `a night begins the evening before`() {
        // Yesterday from 23:00 to 01:00, today from 00:30 to 03:00 with a phase longer than 127 minutes.
        val answer = long(
            Band.SLEEP, 2,
            1, 8, 0x64, 0x05, 60, 0, 2, 60, 3, 60,
            0, 8, 30, 0, 180, 0, 4, 140, 5, 20,
        )
        assertEquals(answer.size, Band.size(answer))
        val (before, now) = Band.sleep(answer, today, zone)
        val yesterday = today.minusDays(1)
        val eve = at(yesterday.minusDays(1), 23)
        val middle = at(yesterday, 0)
        assertEquals(
            BandDay(yesterday, sleeps = listOf(Slept(BandDay.APP, eve, at(yesterday, 1), listOf(Stage(eve, middle, Phase.LIGHT), Stage(middle, at(yesterday, 1), Phase.DEEP))))),
            before,
        )
        // The last phase would go on after waking up, so it is cut off.
        assertEquals(listOf(140.0, 10.0), now.sleeps.single().stages.map { it.minutes })
    }

    @Test
    fun `an answer that was cut off does no harm`() {
        assertTrue(Band.sleep(long(Band.SLEEP, 3, 1, 10, 0x64), today, zone).isEmpty())
        assertTrue(Band.sleep(long(Band.SLEEP), today, zone).isEmpty())
        assertTrue(Band.oxygen(long(Band.OXYGEN, 0, 95), today).isEmpty())
    }

    @Test
    fun `oxygen is the middle of each hour`() {
        val hours = IntArray(48).also { it[6] = 94; it[7] = 97 }
        assertEquals(listOf(BandDay(today.minusDays(2), oxygen = mapOf(180 to 96))), Band.oxygen(long(Band.OXYGEN, 2, *hours), today))
    }

    @Test
    fun `what it measures by itself`() {
        val habits = Habits(30, stress = true, oxygen = false, variability = true)
        val answers = listOf(Band.packet(0x16, 1, 1, 30), Band.packet(0x36, 1, 1), Band.packet(0x2c, 1, 0), Band.packet(0x38, 1, 1))
        assertEquals(habits, Band.habits(answers))
        assertNull(Band.habits(listOf(Band.packet(0x16, 2, 1, 30))))
        assertArrayEquals(Band.packet(0x16, 2, 1, 30), Band.set(habits).first())
        assertArrayEquals(Band.packet(0x16, 2, 2, 0), Band.set(habits.copy(heart = 0)).first())
    }

    private val measured = BandDay(
        today, mapOf(40 to 500, 41 to 300), mapOf(40 to 400), (0..420 step 5).associateWith { 50 + it / 60 } + (600 to 130),
        mapOf(60 to 96, 600 to 99), mapOf(540 to 30, 600 to 50), mapOf(120 to 60, 660 to 20),
        listOf(Slept(BandDay.APP, at(today.minusDays(1), 23), at(today, 7), listOf(Stage(at(today.minusDays(1), 23), at(today, 7), Phase.LIGHT)))),
    )

    @Test
    fun `a day of the band becomes a day`() {
        val eve = BandDay(today.minusDays(1), variability = mapOf(1200 to 10, 1410 to 40))
        val day = dayOf(mapOf(today to measured, eve.date to eve), today, zone)!!
        assertEquals(800, day.steps)
        assertEquals(400, day.metres)
        assertEquals(480, day.night!!.asleep)
        assertEquals(50, day.resting)
        assertTrue(day.restingIsGuess)
        // Only what was measured asleep, also before midnight.
        assertEquals(50.0, day.variability!!, 0.0)
        assertEquals(96.0, day.oxygen!!, 0.0)
        assertEquals(40.0, day.stress!!, 0.0)
        assertEquals(50 to 130, day.lowest to day.highest)
        assertNull(dayOf(mapOf(today to BandDay(today)), today, zone))
        assertNull(dayOf(emptyMap(), today, zone))
    }

    @Test
    fun `the band decides, except when something else counted more`() {
        val other = Day(today, steps = 1000, metres = 300, resting = 58, lowest = 45, highest = 170, breathing = 14.0)
        val both = other.with(Day(today, steps = 800, metres = 400, resting = 50, lowest = 50, highest = 130))
        assertEquals(Day(today, steps = 1000, metres = 400, resting = 50, lowest = 45, highest = 170, breathing = 14.0), both)
        assertEquals(other, other.with(null))
    }

    @Test
    fun `days of the band read back, add up and hold nothing from the future`() {
        assertEquals(measured, BandDay.from(measured.toJson()))
        val later = BandDay(today, steps = mapOf(41 to 350, 50 to 10))
        val both = later.over(measured)
        assertEquals(mapOf(40 to 500, 41 to 350, 50 to 10), both.steps)
        assertEquals(measured.sleeps, both.sleeps)
        val early = measured.before(560)
        assertEquals(setOf(540), early.stress.keys)
        assertTrue(early.steps.isEmpty())
    }

    @Test
    fun `the hours of the band and of a workout are one`() {
        val from = java.time.Instant.ofEpochMilli(at(today, 10))
        val hours = hoursOf(BandDay(today, beats = mapOf(600 to 70, 605 to 90, 660 to 65)), zone, listOf(Hour(from, 80, 160)))
        assertEquals(listOf(Hour(from, 70, 160), Hour(from.plusSeconds(3600), 65, 65)), hours)
    }
}
