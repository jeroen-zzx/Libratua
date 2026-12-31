package io.github.jeroenzzx.libratua

import android.annotation.SuppressLint
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import java.io.IOException

@Composable
fun BandSettings() {
    val app = LocalContext.current.app
    val chosen by app.settings.band.collectAsStateWithLifecycle()
    val band = chosen
    if (band == null) FindBand() else OwnBand(band)
}

/** Looks around and offers what it sees. Nothing is paired. */
@SuppressLint("MissingPermission") // The door is open before it looks.
@Composable
fun FindBand() = Panel(stringResource(R.string.band)) {
    val app = LocalContext.current.app
    val (allowed, ask) = rememberScaleDoor()
    Quiet(stringResource(R.string.band_note))
    if (!allowed) {
        SecondaryButton(stringResource(R.string.allow), ask, Modifier.fillMaxWidth())
        return@Panel
    }
    if (!isBluetoothOn()) {
        Text(stringResource(R.string.bluetooth_off_band))
        return@Panel
    }
    var found by remember { mutableStateOf(emptyList<Chosen>()) }
    var trouble by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try {
            bandsNearby(app).collect { device ->
                val new = Chosen(device.name ?: "H59", device.address)
                if (found.none { it.address == new.address }) found = found + new
            }
        } catch (e: IOException) {
            trouble = e.message
        }
    }
    trouble?.let { Text(stringResource(R.string.listening_failed, it), color = MaterialTheme.colorScheme.error) }
    if (found.isEmpty()) Text(stringResource(R.string.band_looking), Modifier.announced())
    Column {
        found.forEach { one ->
            ChoiceRow(one.name, false) {
                app.band.choose(one)
                app.scope.launch { app.band.fetch(everything = true) }
            }
        }
    }
    Small(stringResource(R.string.band_connected_elsewhere))
}

/** How the band is doing, in a line or two. */
@Composable
fun BandLine() {
    val app = LocalContext.current.app
    val state by app.band.now.collectAsStateWithLifecycle()
    val words = listOfNotNull(
        state.battery?.let { stringResource(if (state.charging) R.string.battery_charging else R.string.battery, it) },
        when {
            state.busy -> stringResource(R.string.band_busy)
            else -> state.at?.let { stringResource(R.string.fetched, moment(it)) }
        },
    )
    if (words.isNotEmpty()) Small(words.joinToString(" · "), Modifier.announced())
    if (!state.busy) state.trouble?.let { Text(stringResource(it.text), color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun OwnBand(band: Chosen) {
    val context = LocalContext.current
    val app = context.app
    val state by app.band.now.collectAsStateWithLifecycle()
    val beat by app.band.beat.collectAsStateWithLifecycle()
    val background by app.settings.background.collectAsStateWithLifecycle()
    DisposableEffect(Unit) { onDispose { app.band.clearBeat() } }
    fun run(work: suspend () -> Unit) {
        if (!state.busy) app.scope.launch { work() }
    }

    Panel(band.name) {
        BandLine()
        beat?.let { Text("$it bpm", Modifier.announced(), style = MaterialTheme.typography.displayLarge) }
        SecondaryButton(stringResource(if (state.busy) R.string.busy else R.string.band_fetch), { run { app.band.fetch() } }, Modifier.fillMaxWidth())
        SecondaryButton(stringResource(R.string.band_measure), { run { app.band.measure() } }, Modifier.fillMaxWidth())
        SecondaryButton(stringResource(R.string.band_find), { run { app.band.find() } }, Modifier.fillMaxWidth())
        ToggleRow(stringResource(R.string.band_background), background, stringResource(R.string.band_background_note)) {
            app.settings.background(it)
            BandJob.plan(app)
        }
    }
    Panel(stringResource(R.string.habits)) {
        val habits = state.habits
        if (habits == null) {
            Quiet(stringResource(R.string.habits_unknown))
            return@Panel
        }
        Quiet(stringResource(if (habits.everything) R.string.habits_note else R.string.habits_missing))
        fun set(new: Habits) = run { app.band.set(new) }
        Quiet(stringResource(R.string.habit_heart))
        Loose {
            // Whatever it is set to now is always among them.
            (listOf(0, 5, 10, 15, 30, 60) + habits.heart).distinct().sorted().forEach { minutes ->
                Chip(if (minutes == 0) stringResource(R.string.never) else "$minutes min", habits.heart == minutes) { set(habits.copy(heart = minutes)) }
            }
        }
        ToggleRow(stringResource(R.string.variability), habits.variability) { set(habits.copy(variability = it)) }
        ToggleRow(stringResource(R.string.oxygen), habits.oxygen) { set(habits.copy(oxygen = it)) }
        ToggleRow(stringResource(R.string.stress), habits.stress) { set(habits.copy(stress = it)) }
    }
    Panel(stringResource(R.string.band_trouble)) {
        Quiet(stringResource(R.string.band_trouble_note))
        SecondaryButton(stringResource(R.string.band_fetch_all), { run { app.band.fetch(everything = true) } }, Modifier.fillMaxWidth())
        SecondaryButton(stringResource(R.string.band_log), {
            context.startActivity(
                Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, app.band.log), null),
            )
        }, Modifier.fillMaxWidth())
        var sure by rememberSaveable { mutableStateOf(false) }
        QuietButton(stringResource(if (sure) R.string.band_other_sure else R.string.band_other), { if (sure) app.band.choose(null) else sure = true })
    }
}
