package io.github.jeroenzzx.libratua

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Someone who does not exist, for tests and pictures:
 * `adb shell am start -n io.github.jeroenzzx.libratua.debug/io.github.jeroenzzx.libratua.SeedActivity`.
 * With `--es weigh 75.4` that weight steps on the scale instead, and with `--ez hold true` something else holds the band.
 */
@SuppressLint("MissingPermission")
class SeedActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val kg = intent.getStringExtra("weigh")?.toDoubleOrNull()
        if (intent.getBooleanExtra("hold", false)) {
            val adapter = getSystemService(android.bluetooth.BluetoothManager::class.java).adapter
            app.settings.band.value?.let { adapter.getRemoteDevice(it.address).connectGatt(app, false, object : android.bluetooth.BluetoothGattCallback() {}) }
        } else if (intent.getBooleanExtra("backup", false)) {
            val text = app.backup()
            val before = listOf(app.weighings.all.value, app.days.all.value)
            app.weighings.save(emptyList(), app.weighings.all.value.mapTo(HashSet()) { it.at })
            app.days.save(emptyList(), app.days.all.value.mapTo(HashSet()) { it.date })
            val added = app.restore(text)
            android.util.Log.i("Seed", "backup of ${text.length}, $added, same: ${before == listOf(app.weighings.all.value, app.days.all.value)}")
        } else if (kg != null) {
            app.heard(Frame(kg, null, steady = false, gone = false))
            app.heard(Frame(kg, null, steady = true, gone = false))
            if (!intent.getBooleanExtra("busy", false)) app.heard(Frame(kg, 512, steady = true, gone = false))
        } else {
            fill()
        }
        finish()
    }

    private fun fill() {
        val random = Random(7)
        val zone = zone()
        val today = LocalDate.now()
        app.settings.save(Profile(176, 1988, Sex.FEMALE, 68.0, 9000, 465, 0.8))
        app.settings.welcomed = true
        app.settings.habits = Habits(10, stress = true, oxygen = true, variability = true)
        app.settings.choose(Chosen("H59_TEST", List(6) { "00" }.joinToString(":")))
        app.settings.background(false)
        app.settings.bandAt = System.currentTimeMillis()

        val band = (200L downTo 0).map { ago ->
            val date = today.minusDays(ago)
            val tired = if (ago in 9L..11L) 1 else 0
            val begin = 1350 + random.nextInt(-35, 45) + tired * 70
            val length = 455 + random.nextInt(-55, 45) - tired * 80
            val from = moment(date.minusDays(1), 0, zone) + begin * 60_000L
            var at = from
            val stages = mutableListOf<Stage>()
            val order = listOf(Phase.LIGHT, Phase.DEEP, Phase.LIGHT, Phase.REM, Phase.AWAKE)
            var index = 0
            while (at < from + length * 60_000L) {
                val phase = order[index++ % order.size]
                val minutes = when (phase) {
                    Phase.DEEP -> (34 - index).coerceAtLeast(6)
                    Phase.REM -> 12 + index
                    Phase.AWAKE -> random.nextInt(2, 7)
                    else -> random.nextInt(14, 34)
                }
                stages += Stage(at, at + minutes * 60_000L, phase)
                at += minutes * 60_000L
            }
            val steps = (28..88).associateWith { quarter -> if (random.nextInt(3) == 0) random.nextInt(60, 620) + (if (quarter in 70..73) 500 else 0) else 0 }
            BandDay(
                date, steps, steps.mapValues { (it.value * 0.74).roundToInt() },
                (0..1435 step 10).associateWith { minute ->
                    (if (minute < 420) 53 + 5 * sin(minute / 70.0) + tired * 7 else 74 + 14 * sin(minute / 90.0)).roundToInt() + random.nextInt(-3, 6)
                },
                (0..1380 step 60).associateWith { random.nextInt(94, 99) }, (480..1380 step 30).associateWith { random.nextInt(18, 62) },
                (0..1410 step 30).associateWith { random.nextInt(40, 56) - tired * 14 }, listOf(Slept(BandDay.APP, from, at, stages)),
            )
        }.map { if (it.date == today) it.before(LocalTime.now().toSecondOfDay() / 60) else it }
        val all = band.associateBy { it.date }
        app.band.days.save(band.takeLast(60))
        app.days.save(band.mapNotNull { dayOf(all, it.date, zone) })
        app.weighings.save(
            (200L downTo 0 step 2).map { ago ->
                val kg = 74.6 - (200 - ago) * 0.021 + random.nextDouble(-0.7, 0.7)
                Weighing(moment(today.minusDays(ago), 7 * 60 + random.nextInt(50), zone), (kg * 20).roundToInt() / 20.0, random.nextInt(500, 525))
            },
        )
        app.trainings.save(
            (0..34).map { index ->
                val from = moment(today.minusDays(1L + index * 3), 18 * 60, zone)
                val minutes = random.nextInt(28, 70)
                Training(
                    "seed-$index", "io.github.jeroenzzx.salustua", listOf(56, 8, 70)[index % 3], null, from, from + minutes * 60_000L,
                    minutes * 9, if (index % 3 == 2) null else minutes * 160, random.nextInt(128, 152), random.nextInt(160, 181),
                )
            },
        )
    }
}
