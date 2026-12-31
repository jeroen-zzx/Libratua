package io.github.jeroenzzx.libratua

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class BodyTest {
    private val zone = ZoneId.of("UTC")
    private val day = 86_400_000L
    private val now = moment(LocalDate.of(2026, 6, 1), 0, zone)
    private val man = Profile(180, 1986, Sex.MALE)

    @Test
    fun `fat follows the formula`() {
        // Worked out by hand: lean 29.34792 + 25.6 + 12.226 - 3.4 - 2.168 = 61.60592, less 0.8, of 80 kilos.
        val body = bodyOf(Weighing(now, 80.0, 500), man, zone)!!
        assertEquals((1 - (61.60592 - 0.8) / 80) * 100, body.fat, 0.001)
        assertEquals(10 * 80 + 6.25 * 180 - 200 + 5, body.rest.toDouble(), 1.0)
        assertTrue(body.water in 45.0..65.0 && body.bone in 2.0..4.5 && body.muscle in 30.0..55.0)
    }

    @Test
    fun `clothes do not count as body`() {
        assertEquals(bodyOf(Weighing(now, 80.0, 500), man, zone), bodyOf(Weighing(now, 81.0, 500, 1.0), man, zone))
    }

    @Test
    fun `without resistance or profile there is no estimate`() {
        assertNull(bodyOf(Weighing(now, 80.0), man, zone))
        assertNull(bodyOf(Weighing(now, 80.0, 500), man.copy(sex = Sex.UNSAID), zone))
        assertNull(bodyOf(Weighing(now, 80.0, 500), Profile(), zone))
    }

    @Test
    fun `a profile reads back`() {
        val whole = Profile(180, 1986, Sex.FEMALE, 72.5, 9000, 480, 0.8)
        assertEquals(whole, Profile.from(whole.toJson()))
        assertEquals(Profile(), Profile.from(Profile().toJson()))
    }

    private fun weighings(vararg kg: Double) = kg.mapIndexed { index, value -> Weighing(now - (kg.size - 1 - index) * day, value) }

    @Test
    fun `the trend leaves out one strange day`() {
        val line = trend(weighings(80.0, 80.0, 80.0, 83.0))
        assertEquals(80.0, line[2].kg, 0.001)
        assertTrue(line[3].kg in 80.1..80.6)
    }

    @Test
    fun `pace and the day the goal is reached`() {
        val all = (0..20).map { Weighing(now - (20 - it) * day, 82.0 - it * 0.1) }
        val pace = pace(all, now)!!
        assertEquals(-0.7, pace, 0.001)
        assertNull(pace(all.takeLast(5), now))
        val today = LocalDate.of(2026, 6, 1)
        assertEquals(Outlook.On(today.plusDays(50)), outlook(80.0, 75.0, pace, today))
        assertEquals(Outlook.NotLikeThis, outlook(80.0, 85.0, pace, today))
        assertEquals(Outlook.Reached, outlook(75.2, 75.0, pace, today))
        assertNull(outlook(80.0, 75.0, null, today))
    }

    @Test
    fun `someone else in the house is not the owner`() {
        val before = weighings(80.0, 80.2, 79.9)
        assertTrue(isOwner(81.0, before, now))
        assertFalse(isOwner(62.0, before, now))
        assertFalse(isOwner(80.0, emptyList(), now))
        assertFalse(isOwner(80.0, before, now + 90 * day))
    }
}
