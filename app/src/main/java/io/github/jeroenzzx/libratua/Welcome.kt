package io.github.jeroenzzx.libratua

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private const val STEPS = 4

/** What someone who has never seen the app wants to know first. Nothing in it has to be answered. */
@Composable
fun WelcomeScreen(onDone: () -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    BackHandler(enabled = step > 0) { step-- }
    val last = step == STEPS - 1
    key(step) {
        Page(
            stringResource(
                when (step) {
                    0 -> R.string.welcome
                    1 -> R.string.scale
                    2 -> R.string.band
                    else -> R.string.connect
                },
            ),
            bottom = {
                if (!last) SecondaryButton(stringResource(R.string.skip), onDone, Modifier.weight(1f))
                PrimaryButton(stringResource(if (last) R.string.begin else R.string.next_page), { if (last) onDone() else step++ }, Modifier.weight(1f))
            },
        ) {
            when (step) {
                0 -> AboutApp()
                1 -> AboutScale()
                2 -> AboutBand()
                else -> AboutHealth()
            }
            Small(stringResource(R.string.page_of, step + 1, STEPS))
        }
    }
}

/** All of it on one page, to read again from the settings. */
@Composable
fun Explanation() {
    AboutApp()
    AboutScale()
    Panel(stringResource(R.string.band)) { Quiet(stringResource(R.string.band_note)) }
    AboutHealth()
    AboutScores()
}

@Composable
private fun AboutApp() {
    Panel {
        Text(stringResource(R.string.welcome_what), style = MaterialTheme.typography.titleLarge)
        Tabs.zip(listOf(R.string.about_today, R.string.about_weight, R.string.about_sleep, R.string.about_trends, R.string.about_settings))
            .forEach { (tab, note) ->
                Hairline()
                Row(Modifier.together(), Arrangement.spacedBy(16.dp)) {
                    Icon(tab.icon, null, Modifier.padding(top = 2.dp).size(20.dp), Fold.Sand)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(tab.title), style = MaterialTheme.typography.titleMedium)
                        Quiet(stringResource(note))
                    }
                }
            }
    }
    Panel(stringResource(R.string.yours)) {
        Quiet(stringResource(R.string.privacy))
        Hairline()
        Quiet(stringResource(R.string.medical))
    }
}

@Composable
private fun AboutScale() = Panel(stringResource(R.string.scale)) {
    val (allowed, ask) = rememberScaleDoor()
    Quiet(stringResource(R.string.scale_note))
    if (allowed) Text(stringResource(R.string.allowed))
    else SecondaryButton(stringResource(R.string.allow), ask, Modifier.fillMaxWidth())
}

@Composable
private fun AboutBand() {
    val chosen by LocalContext.current.app.settings.band.collectAsStateWithLifecycle()
    val band = chosen
    if (band == null) FindBand() else Panel(band.name) {
        Quiet(stringResource(R.string.band_chosen))
        BandLine()
    }
}

@Composable
private fun AboutHealth() {
    val health = LocalContext.current.app.health
    Panel(stringResource(R.string.connect)) {
        Quiet(stringResource(R.string.connect_note))
        if (!health.available) {
            Text(stringResource(R.string.health_missing))
        } else {
            val (open, ask) = rememberHealthDoor()
            if (open == true) Text(stringResource(R.string.allowed))
            else if (open == false) SecondaryButton(stringResource(R.string.allow), ask, Modifier.fillMaxWidth())
        }
    }
    Panel("Salustua") { Quiet(stringResource(R.string.salustua_note)) }
}

@Composable
private fun AboutScores() = Panel(stringResource(R.string.scores)) {
    listOf(
        R.string.recovery to R.string.about_recovery, R.string.sleep_score to R.string.about_sleep_score,
        R.string.vitals to R.string.about_vitals, R.string.trend to R.string.trend_note,
    ).forEachIndexed { index, (title, note) ->
        if (index > 0) Hairline()
        Column(Modifier.together()) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Quiet(stringResource(note))
        }
    }
}
