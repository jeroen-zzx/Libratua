package io.github.jeroenzzx.libratua

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class InsightTest {
    private val zone = ZoneId.of("Europe/Amsterdam")
    private val today = LocalDate.of(2026, 5, 20)

    private fun night(date: LocalDate, asleep: Int = 450, late: Int = 0) = moment(date.minusDays(1), 23 * 60, zone).let { eleven ->
        val from = eleven + late * 60_000L
        Night(from, from + (asleep + 20) * 60_000L, asleep, 20, asleep / 5, asleep / 5)
    }

    /** Four weeks that are all much alike. */
    private val usual = (0L..28).map { today.minusDays(it) }.associateWith { date ->
        val wave = (date.dayOfMonth % 3) - 1
        Day(date, 8000 + 100 * wave, night = night(date), resting = 55 + wave, variability = 50.0 + 2 * wave, oxygen = 96.0)
    }

    private fun with(change: Day.() -> Day) = usual + (today to usual.getValue(today).change())

    @Test
    fun `a usual day is about 75`() {
        assertTrue(recovery(with { copy(resting = 55, variability = 50.0) }, today, 450, zone)!!.total in 75..90)
    }

    @Test
    fun `a bad night with a fast heart scores low`() {
        val score = recovery(with { copy(resting = 63, variability = 36.0, night = night(today, 280)) }, today, 450, zone)!!
        assertTrue("${score.total}", score.total < 40)
    }

    @Test
    fun `recovery needs a night, a heart and something to compare with`() {
        assertNull(recovery(with { copy(night = null) }, today, 450, zone))
        assertNull(recovery(with { copy(resting = null, variability = null) }, today, 450, zone))
        assertNull(recovery(usual.filterKeys { it > today.minusDays(5) }, today, 450, zone))
        assertEquals(2, recovery(with { copy(variability = null) }, today, 450, zone)!!.parts.size)
    }

    @Test
    fun `sleep score, and only from what is known`() {
        assertEquals(100, sleepScore(usual, today, 450, zone)!!.total)
        assertTrue(sleepScore(with { copy(night = night(today, 300, late = 150)) }, today, 450, zone)!!.total < 65)
        val plain = mapOf(today to Day(today, night = Night(0, 1, 450)))
        assertEquals(listOf(R.string.part_duration), sleepScore(plain, today, 450, zone)!!.parts.map { it.title })
    }

    @Test
    fun `bedtime before and after midnight are near each other`() {
        assertEquals(660, bedtime(night(today), zone))
        assertEquals(750, bedtime(night(today, late = 90), zone))
        assertEquals(660, usualBedtime(usual, today, zone))
    }

    @Test
    fun `sleeping in makes up for being short`() {
        assertEquals(0, sleepDebt(usual, today, 450))
        assertEquals(60, sleepDebt(with { copy(night = night(today, 390)) }, today, 450))
        assertEquals(0, sleepDebt(with { copy(night = night(today, 600)) }, today, 450))
        assertNull(sleepDebt(usual.filterKeys { it > today.minusDays(2) }, today, 450))
    }

    @Test
    fun `only what is outside your own normal stands out`() {
        assertTrue(vitals(usual, today).none { it.outside })
        val strange = vitals(with { copy(resting = 66, oxygen = 99.0) }, today)
        assertEquals(listOf(Metric.RESTING), strange.filter { it.outside }.map { it.metric })
        assertTrue(vitals(with { copy(oxygen = 90.0) }, today).any { it.outside })
        assertFalse(vitals(usual.filterKeys { it > today.minusDays(3) }, today).any { it.outside })
    }

    @Test
    fun `a report leaves out today where it is not over yet`() {
        val days = usual.mapValues { (date, day) ->
            day.copy(steps = if (date == today) 10 else if (date >= today.minusDays(7)) 9000 else 8000)
        }
        val run = Training("a", "x", 56, null, moment(today, 600, zone), moment(today, 640, zone))
        val weighings = listOf(Weighing(moment(today.minusDays(10), 0, zone), 80.0), Weighing(moment(today, 0, zone), 79.0))
        val report = report(days, listOf(run), weighings, today, 7, zone)
        assertEquals(Change(Metric.STEPS, 9000.0, 8000.0), report.changes.first())
        assertEquals(40 to 0, report.minutes to report.minutesBefore)
        assertTrue(report.kgChange!! < 0)
        assertTrue(report(emptyMap(), emptyList(), emptyList(), today, 7, zone).changes.isEmpty())
    }

    @Test
    fun `the scale of a chart is round and holds everything`() {
        assertEquals(listOf(0, 2000, 4000, 6000, 8000, 10000), scale(0, 9500))
        assertEquals(listOf(795, 800, 805), scale(795, 805, 10))
        assertTrue(scale(5, 5).size >= 2)
    }
}
