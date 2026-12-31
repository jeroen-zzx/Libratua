package io.github.jeroenzzx.libratua

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class DaysTest {
    private val zone = ZoneId.of("Europe/Amsterdam")
    private val date = LocalDate.of(2026, 3, 10)
    private fun at(hour: Int, minute: Int = 0, day: LocalDate = date) = moment(day, hour * 60 + minute, zone)
    private val eve = date.minusDays(1)

    private val phased = Slept(
        "a", at(23, 0, eve), at(7),
        listOf(
            Stage(at(23, 0, eve), at(1), Phase.LIGHT), Stage(at(1), at(3), Phase.DEEP), Stage(at(3), at(3, 30), Phase.AWAKE),
            Stage(at(3, 30), at(5), Phase.REM), Stage(at(5), at(7), Phase.LIGHT),
        ),
    )

    @Test
    fun `a night belongs to the day of waking up`() {
        val night = nights(listOf(phased), zone).getValue(date)
        assertEquals(listOf(450, 30, 120, 90), listOf(night.asleep, night.awake, night.deep, night.rem))
        assertEquals(at(23, 0, eve) to at(7), night.from to night.to)
    }

    @Test
    fun `two apps that saw the same night count once`() {
        val plain = Slept("b", at(22, 0, eve), at(8), emptyList())
        assertEquals(450, nights(listOf(plain, phased), zone).getValue(date).asleep)
        assertEquals(600, nights(listOf(plain), zone).getValue(date).asleep)
        assertNull(nights(listOf(plain), zone).getValue(date).deep)
    }

    @Test
    fun `a nap counts as sleep but is not the night`() {
        val nap = Slept("a", at(14), at(14, 30), emptyList())
        val night = nights(listOf(nap, phased), zone).getValue(date)
        assertEquals(480, night.asleep)
        assertEquals(at(7), night.to)
    }

    @Test
    fun `a night in two halves is one`() {
        val halves = listOf(Slept("a", at(0), at(3), emptyList()), Slept("a", at(4), at(7), emptyList()))
        val night = nights(halves, zone).getValue(date)
        assertEquals(360, night.asleep)
        assertEquals(at(0) to at(7), night.from to night.to)
    }

    @Test
    fun `resting heart rate takes enough measurements`() {
        val night = nights(listOf(phased), zone).getValue(date)
        val beats = (0..19).map { at(2, it) to 70 - it }
        assertEquals(53, restingFrom(beats, night))
        assertNull(restingFrom(beats.take(9), night))
        assertNull(restingFrom(beats, null))
    }

    @Test
    fun `days and workouts read back`() {
        val night = nights(listOf(phased), zone).getValue(date)
        val day = Day(date, 9000, 7000, 400, night, 52, true, 48.5, 96.0, 14.2, 0.3, 45, 150, 35.0)
        assertEquals(day, dayFrom(day.toJson()))
        assertEquals(Day(date), dayFrom(Day(date).toJson()))
        assertTrue(Day(date).isEmpty)
        val training = Training("x", "a", 56, "Run", 1, 2, 300, 5000, 150, 175)
        assertEquals(training, trainingFrom(training.toJson()))
    }

    @Test
    fun `what was known stays`() {
        assertEquals(Day(date, steps = 5, resting = 50), Day(date, steps = 5).over(Day(date, steps = 3, resting = 50)))
    }

    @Test
    fun `a weighing under another name is not new`() {
        val here = listOf(Weighing(1_000_000, 80.0, clothes = 1.0))
        val found = listOf(Weighing(1_030_000, 79.0, from = "x"), Weighing(9_000_000, 79.0, from = "x"), Weighing(5_000_000, 78.0, from = "x"))
        assertEquals(listOf(9_000_000L), newWeighings(here, found, setOf(5_000_000)).map { it.at })
    }

    @Test
    fun `a deleted workout goes, but not one out of a backup`() {
        fun training(id: String, from: Long) = Training(id, "a", 56, null, from, from + 1)
        val here = listOf(training("old", 5), training("kept", 20), training("deleted", 30), training("restored-x", 40), training("restored-y", 50))
        val found = listOf(training("kept", 20), training("new", 50))
        assertEquals(setOf("deleted", "restored-y"), goneTrainings(here, found, 10))
    }
}
