package io.github.jeroenzzx.libratua

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

/** The frames have the shape of those of a real scale, with a made up weight, resistance and time. */
class ScaleTest {
    private fun frame(hex: String) = frameOf(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())!!

    private val settling = frame("0204ea0701020304050000" + "a836")
    private val steady = frame("0224ea0701020304050000" + "b036")
    private val busy = frame("0224ea070102030405feff" + "b036")
    private val ready = frame("0226ea070102030405f401" + "b036")
    private val gone = frame("02a6ea070102030405f401" + "b036")
    private val goneWithout = frame("02a4ea0701020304050000" + "b036")

    @Test
    fun `weight and resistance come out of a frame`() {
        assertEquals(Frame(69.96, null, steady = false, gone = false), settling)
        assertEquals(Frame(70.0, null, steady = true, gone = false), busy)
        assertEquals(Frame(70.0, 500, steady = true, gone = false), ready)
        assertEquals(Frame(70.0, 500, steady = true, gone = true), gone)
    }

    @Test
    fun `pounds become kilos and something else is no frame`() {
        assertEquals(45.36, frame("0324ea0701020304050000" + "1027").kg, 0.01)
        assertNull(frameOf(ByteArray(10)))
    }

    @Test
    fun `a weighing goes from stepping on to a result, once`() {
        val weigher = Weigher()
        val steps = listOf(settling, steady, busy, ready).map { weigher.take(it); weigher.step.value }
        assertEquals(listOf(Step.Settling(69.96), Step.Measuring(70.0), Step.Measuring(70.0), Step.Done(70.0, 500)), steps)
        weigher.clear()
        listOf(ready, settling, gone, gone).forEach(weigher::take)
        assertEquals(Step.Empty, weigher.step.value)
        weigher.take(settling)
        assertEquals(Step.Settling(69.96), weigher.step.value)
    }

    @Test
    fun `what the scale repeats when nobody is there is no weighing`() {
        val weigher = Weigher()
        weigher.take(gone)
        assertEquals(Step.Empty, weigher.step.value)
    }

    @Test
    fun `stepping off early keeps the weight if it was known`() {
        val weigher = Weigher()
        listOf(settling, steady, goneWithout).forEach(weigher::take)
        assertEquals(Step.Done(70.0, null), weigher.step.value)
        weigher.clear()
        listOf(settling, goneWithout).forEach(weigher::take)
        assertEquals(Step.Empty, weigher.step.value)
    }

    @Test
    fun `a weighing reads back as it was written`() {
        listOf(Weighing(1, 70.0, 500), Weighing(2, 70.05, null, 1.0, 20.5, "a", true)).forEach { assertEquals(it, Weighing.from(it.toJson())) }
    }

    @Test
    fun `records are counted for each app`() {
        val times = (1L..3).map(Instant::ofEpochSecond)
        assertEquals(
            listOf(Source("b", 1, times[2]), Source("a", 2, times[1])),
            sourcesOf(listOf("a" to times[0], "a" to times[1], "b" to times[2])),
        )
    }
}
