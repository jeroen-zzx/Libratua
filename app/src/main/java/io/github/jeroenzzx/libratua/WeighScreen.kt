package io.github.jeroenzzx.libratua

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val NEEDED = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

private fun Context.bluetoothAllowed() =
    NEEDED.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

private fun Context.bluetoothOn() = getSystemService(BluetoothManager::class.java).adapter?.isEnabled == true

/** Whether the scale may be listened to, and the way to ask for it. */
@Composable
fun rememberScaleDoor(): Pair<Boolean, () -> Unit> {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(context.bluetoothAllowed()) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        allowed = context.bluetoothAllowed()
    }
    LifecycleResumeEffect(Unit) {
        allowed = context.bluetoothAllowed()
        onPauseOrDispose {}
    }
    return allowed to { ask.launch(NEEDED) }
}

@Composable
fun WeighScreen(onProfile: () -> Unit) = Page(stringResource(R.string.weight)) {
    val app = LocalContext.current.app
    val all by app.weighings.all.collectAsStateWithLifecycle()
    val profile by app.settings.profile.collectAsStateWithLifecycle()
    val (allowed, ask) = rememberScaleDoor()
    val on = isBluetoothOn()
    when {
        !allowed -> Panel(stringResource(R.string.scale)) {
            Quiet(stringResource(R.string.scale_allow))
            PrimaryButton(stringResource(R.string.allow), ask, Modifier.fillMaxWidth())
        }
        !on -> Panel(stringResource(R.string.scale)) { Text(stringResource(R.string.bluetooth_off)) }
        else -> Weigh(profile)
    }
    if (all.isNotEmpty()) TrendPanel(all, profile, onProfile)
    all.firstOrNull { it.ohm != null || it.fat != null }?.let { BodyPanel(it, profile, onProfile) }
    Before(all)
}

@Composable
fun isBluetoothOn(): Boolean {
    val context = LocalContext.current
    var on by remember { mutableStateOf(context.bluetoothOn()) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(from: Context, intent: Intent) {
                on = context.bluetoothOn()
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        on = context.bluetoothOn()
        onDispose { context.unregisterReceiver(receiver) }
    }
    return on
}

/** The weighing that is going on. It listens only while this is in sight. */
@Composable
private fun Weigh(profile: Profile) = Panel(stringResource(R.string.scale)) {
    val app = LocalContext.current.app
    val owner = LocalLifecycleOwner.current
    val step by app.weigher.step.collectAsStateWithLifecycle()
    val outcome by app.outcome.collectAsStateWithLifecycle()
    var trouble by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            trouble = null
            try {
                listen(app).collect(app::heard)
            } catch (e: IOException) {
                trouble = e.message
            }
        }
    }
    trouble?.let { Text(stringResource(R.string.listening_failed, it), color = MaterialTheme.colorScheme.error) }
    val done = outcome
    if (done != null) {
        Result(done, profile)
        return@Panel
    }
    when (val now = step) {
        is Step.Settling -> Text(kilos(now.kg), style = MaterialTheme.typography.displayLarge)
        is Step.Measuring -> Text(kilos(now.kg), style = MaterialTheme.typography.displayLarge)
        else -> {}
    }
    Quiet(
        stringResource(
            when (step) {
                is Step.Settling -> R.string.settling
                is Step.Measuring -> R.string.measuring
                else -> R.string.step_on
            },
        ),
        Modifier.announced(),
    )
}

@Composable
private fun Result(outcome: Outcome, profile: Profile) {
    val app = LocalContext.current.app
    val weighing = outcome.weighing
    Text(kilos(weighing.net), style = MaterialTheme.typography.displayLarge)
    Quiet(stringResource(if (outcome.kept) R.string.kept else R.string.whose), Modifier.announced())
    if (weighing.ohm == null) Small(stringResource(R.string.no_resistance))
    ToggleRow(stringResource(R.string.dressed, kilos(profile.clothes)), weighing.clothes > 0) { on ->
        val changed = weighing.copy(clothes = if (on) profile.clothes else 0.0)
        if (outcome.kept) app.keep(changed) else app.dress(changed)
    }
    if (outcome.kept) {
        SecondaryButton(stringResource(R.string.ready), app::clearOutcome, Modifier.fillMaxWidth())
        QuietButton(stringResource(R.string.not_me), {
            app.remove(weighing)
            app.clearOutcome()
        })
    } else {
        PrimaryButton(stringResource(R.string.keep), { app.keep(weighing) }, Modifier.fillMaxWidth())
        SecondaryButton(stringResource(R.string.discard), app::clearOutcome, Modifier.fillMaxWidth())
    }
}

@Composable
private fun TrendPanel(all: List<Weighing>, profile: Profile, onProfile: () -> Unit) = Panel(stringResource(R.string.trend)) {
    var length by rememberSaveable { mutableIntStateOf(90) }
    val now = System.currentTimeMillis()
    val line = remember(all) { trend(all) }
    val last = line.last()
    val pace = remember(all) { pace(all, now) }
    Text(kilos(last.kg), style = MaterialTheme.typography.displayLarge)
    if (pace != null) Quiet(stringResource(R.string.per_week, signed(pace, 2)))
    val from = LocalDate.now().minusDays(length.toLong())
    val start = from.atStartOfDay(zone()).toInstant().toEpochMilli()
    Lines(
        start.toDouble(), now.toDouble(), line.filter { it.at >= start }.map { Spot(it.at.toDouble(), it.kg) },
        listOf(shortDate(from), shortDate(from.plusDays(length / 2L)), stringResource(R.string.now)), 1, ::kilos,
        all.filter { it.at >= start }.map { Spot(it.at.toDouble(), it.net) }, profile.weightGoal,
    )
    Lengths(length) { length = it }
    val goal = profile.weightGoal
    if (goal == null) {
        QuietButton(stringResource(R.string.set_goal), onProfile)
    } else {
        Hairline()
        Figure(
            stringResource(R.string.goal), kilos(goal),
            when (val outlook = outlook(last.kg, goal, pace, LocalDate.now())) {
                Outlook.Reached -> stringResource(R.string.goal_reached)
                is Outlook.On -> stringResource(R.string.goal_on, DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).format(outlook.date))
                Outlook.NotLikeThis -> stringResource(R.string.goal_not)
                null -> stringResource(R.string.goal_unknown)
            },
        )
    }
    Small(stringResource(R.string.trend_note))
}

@Composable
private fun BodyPanel(weighing: Weighing, profile: Profile, onProfile: () -> Unit) = Panel(stringResource(R.string.body)) {
    val body = remember(weighing, profile) { bodyOf(weighing, profile, zone()) }
    profile.heightCm?.let { Figure(stringResource(R.string.bmi), number(bmi(weighing.net, it), 1)) }
    if (body != null) {
        Figure(stringResource(R.string.fat), "${number(body.fat, 1)}%", kilos(weighing.net * body.fat / 100))
        Figure(stringResource(R.string.muscle), "${number(body.muscle, 1)}%", kilos(weighing.net * body.muscle / 100))
        Figure(stringResource(R.string.water), "${number(body.water, 1)}%")
        Figure(stringResource(R.string.bone), kilos(body.bone))
        Figure(stringResource(R.string.visceral), number(body.visceral))
        Figure(stringResource(R.string.at_rest), "${number(body.rest.toDouble())} kcal")
    } else {
        weighing.fat?.let { Figure(stringResource(R.string.fat), "${number(it, 1)}%", kilos(weighing.net * it / 100)) }
    }
    if (!profile.complete) {
        Quiet(stringResource(R.string.profile_needed))
        SecondaryButton(stringResource(R.string.fill_in), onProfile)
    } else if (body == null && weighing.fat == null) {
        Quiet(stringResource(R.string.body_strange))
    }
    Small(stringResource(R.string.body_note, moment(weighing.at)))
}

@Composable
private fun Before(all: List<Weighing>) {
    val context = LocalContext.current
    val app = context.app
    var every by rememberSaveable { mutableStateOf(false) }
    var typed by rememberSaveable { mutableStateOf<String?>(null) }
    Panel(stringResource(R.string.before)) {
        (if (every) all else all.take(5)).forEachIndexed { index, weighing ->
            if (index > 0) Hairline()
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f).together()) {
                    Text(kilos(weighing.net), style = MaterialTheme.typography.titleLarge)
                    Small(
                        listOfNotNull(
                            moment(weighing.at), weighing.from?.let(context::nameOf),
                            if (weighing.clothes > 0) stringResource(R.string.with_clothes) else null,
                        ).joinToString(" · "),
                    )
                }
                QuietButton(stringResource(R.string.delete), { app.remove(weighing) })
            }
        }
        if (all.size > 5) QuietButton(stringResource(if (every) R.string.show_less else R.string.show_all, all.size), { every = !every })
        val text = typed
        if (text == null) {
            SecondaryButton(stringResource(R.string.by_hand), { typed = "" })
        } else {
            NumberField(stringResource(R.string.weight_kg), text) { typed = it }
            val kg = text.number()?.takeIf { it in 20.0..400.0 }
            PrimaryButton(stringResource(R.string.keep), {
                if (kg != null) app.keepTyped(kg)
                typed = null
            }, Modifier.fillMaxWidth(), kg != null)
            QuietButton(stringResource(R.string.cancel), { typed = null })
        }
    }
}
