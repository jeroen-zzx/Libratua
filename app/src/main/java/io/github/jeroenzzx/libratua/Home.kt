package io.github.jeroenzzx.libratua

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate

/** Everything known, by day. */
@Composable
fun rememberDays(): Map<LocalDate, Day> {
    val all by LocalContext.current.app.days.all.collectAsStateWithLifecycle()
    return remember(all) { all.associateBy { it.date } }
}

/** The day it is now. Someone who leaves the app open overnight finds a new day when they come back to it. */
@Composable
fun rememberToday(): LocalDate {
    var today by remember { mutableStateOf(LocalDate.now()) }
    LifecycleResumeEffect(Unit) {
        today = LocalDate.now()
        onPauseOrDispose {}
    }
    return today
}

/** Asks for everything to read and to write, and fetches what then is allowed. Null while that is not known. */
@Composable
fun rememberHealthDoor(): Pair<Boolean?, () -> Unit> {
    val app = LocalContext.current.app
    var open by remember { mutableStateOf<Boolean?>(null) }
    LifecycleResumeEffect(Unit) {
        val job = app.scope.launch { open = app.health.canReadAll() }
        onPauseOrDispose { job.cancel() }
    }
    val ask = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
        if (granted.containsAll(HealthStore.WRITING)) app.settings.share(true)
        app.scope.launch {
            open = app.health.canReadAll()
            app.sync()
        }
    }
    return open to { ask.launch(app.health.reading + HealthStore.WRITING) }
}

@Composable
fun HomeScreen(onOpen: (Chapter) -> Unit) = Page(stringResource(R.string.today)) {
    val app = LocalContext.current.app
    val days = rememberDays()
    val today = rememberToday()
    val profile by app.settings.profile.collectAsStateWithLifecycle()
    val sync by app.sync.collectAsStateWithLifecycle()
    val trainings by app.trainings.all.collectAsStateWithLifecycle()
    val weighings by app.weighings.all.collectAsStateWithLifecycle()
    val (open, ask) = rememberHealthDoor()

    val band by app.settings.band.collectAsStateWithLifecycle()
    if (band == null) Panel(stringResource(R.string.band)) {
        Quiet(stringResource(R.string.band_none))
        SecondaryButton(stringResource(R.string.band_choose), { onOpen(Chapter.BAND) })
    } else if (days.isEmpty()) Panel(stringResource(R.string.band)) { BandLine() }
    if (!app.health.available) Panel { Text(stringResource(R.string.health_missing)) }
    else if (open == false && days.isEmpty()) Panel(stringResource(R.string.connect)) {
        Quiet(stringResource(R.string.connect_note))
        PrimaryButton(stringResource(R.string.allow), ask, Modifier.fillMaxWidth())
    }
    sync.trouble?.let { Panel { Text(stringResource(R.string.health_failed, it), color = MaterialTheme.colorScheme.error) } }
    if (open == true && days.isEmpty() && band == null && !sync.busy) Panel(stringResource(R.string.empty)) {
        Quiet(stringResource(R.string.empty_note))
        SecondaryButton(stringResource(R.string.see_sources), { onOpen(Chapter.SOURCES) })
    }

    val day = days[today]
    if (days.isNotEmpty()) {
        Recovery(days, today, profile)
        Panel(stringResource(R.string.so_far)) {
            val steps = day?.steps ?: 0
            Progress(
                stringResource(R.string.steps), stringResource(R.string.of, number(steps.toDouble()), number(profile.stepGoal.toDouble())),
                steps / profile.stepGoal.toFloat(),
            )
            day?.night?.let {
                Progress(stringResource(R.string.sleep), stringResource(R.string.of, hours(it.asleep), hours(profile.sleepGoal)), it.asleep / profile.sleepGoal.toFloat())
            }
            day?.metres?.let { Figure(stringResource(R.string.distance), "${number(it / 1000.0, 1)} km") }
            day?.activeKcal?.let { Figure(stringResource(R.string.active_calories), "${number(it.toDouble())} kcal") }
        }
        Vitals(days, today)
        HeartToday(today, sync.at)
        day?.stress?.let { stress ->
            Panel(stringResource(R.string.stress)) {
                Figure(
                    stringResource(if (stress < 30) R.string.stress_calm else if (stress < 60) R.string.stress_usual else if (stress < 80) R.string.stress_raised else R.string.stress_high),
                    number(stress), stringResource(R.string.stress_note),
                )
            }
        }
    }
    val line = remember(weighings) { trend(weighings) }
    line.lastOrNull()?.let { last ->
        Panel(stringResource(R.string.weight)) {
            val month = line.lastOrNull { it.at <= last.at - 28 * 86_400_000L }
            Figure(stringResource(R.string.trend), kilos(last.kg), month?.let { stringResource(R.string.four_weeks, signed(last.kg - it.kg)) })
        }
    }
    if (trainings.isNotEmpty()) Panel(stringResource(R.string.workouts)) { Trainings(trainings.take(3)) }
    if (band != null && days.isNotEmpty()) BandLine()
    if (open == true || band != null) {
        QuietButton(stringResource(if (sync.busy) R.string.busy else R.string.refresh), { app.refresh(asked = true) })
    }
    if (open == false && days.isNotEmpty()) {
        Panel {
            Quiet(stringResource(R.string.more_to_allow))
            SecondaryButton(stringResource(R.string.allow), ask)
        }
    }
}

@Composable
private fun Recovery(days: Map<LocalDate, Day>, today: LocalDate, profile: Profile) = Panel(stringResource(R.string.recovery)) {
    val score = remember(days, today, profile.sleepGoal) { recovery(days, today, profile.sleepGoal, zone()) }
    if (score != null) {
        ScoreParts(
            score,
            stringResource(if (score.total >= 80) R.string.recovery_good else if (score.total >= 60) R.string.recovery_usual else R.string.recovery_low),
        )
        Small(stringResource(R.string.recovery_note))
        return@Panel
    }
    val known = (1L..28).count { back -> days[today.minusDays(back)]?.let { it.resting != null || it.variability != null } == true }
    Quiet(
        when {
            days[today]?.night == null -> stringResource(R.string.recovery_no_night)
            known < ENOUGH -> (ENOUGH - known).let { pluralStringResource(R.plurals.recovery_wait, it, it) }
            else -> stringResource(R.string.recovery_no_heart)
        },
    )
}

@Composable
private fun Vitals(days: Map<LocalDate, Day>, today: LocalDate) {
    val vitals = remember(days, today) { vitals(days, today) }
    if (vitals.isEmpty()) return
    Panel(stringResource(R.string.vitals)) {
        val outside = vitals.count { it.outside }
        if (vitals.any { it.usual != null }) {
            Text(
                when (outside) {
                    0 -> stringResource(R.string.vitals_fine)
                    else -> pluralStringResource(R.plurals.vitals_outside, outside, outside)
                },
            )
        }
        vitals.forEachIndexed { index, vital ->
            if (index > 0) Hairline()
            val usual = vital.usual
            val note = when {
                usual == null -> stringResource(R.string.usual_unknown)
                vital.metric == Metric.OXYGEN -> stringResource(R.string.usual_from, vital.metric.words(usual.start))
                else -> stringResource(R.string.usual_between, vital.metric.words(usual.start), vital.metric.words(usual.endInclusive))
            }
            val guess = vital.metric == Metric.RESTING && days[today]?.restingIsGuess == true
            Row(Modifier.fillMaxWidth().together(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(vital.metric.title))
                    Small(if (guess) note + " · " + stringResource(R.string.estimated) else note)
                    if (vital.outside) Text(
                        stringResource(if (usual != null && vital.now < usual.start) R.string.lower else R.string.higher),
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(vital.metric.words(vital.now), style = MaterialTheme.typography.titleLarge)
            }
        }
        if (outside >= 2) Small(stringResource(R.string.vitals_note))
    }
}

/** Looked up each time and not kept. */
@Composable
private fun HeartToday(today: LocalDate, fetched: Long?) {
    val app = LocalContext.current.app
    val own by app.band.days.all.collectAsStateWithLifecycle()
    val hours by produceState(emptyList<Hour>(), today, fetched, own) {
        value = try {
            // The band every so many minutes, and other apps such as Salustua during a workout.
            hoursOf(own.find { it.date == today }, zone(), app.health.hours(today))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            hoursOf(own.find { it.date == today }, zone(), emptyList()) // The panel above tells when Health Connect fails.
        }
    }
    if (hours.isNotEmpty()) Panel(stringResource(R.string.heart_today)) { Hours(hours) }
}

@Composable
fun Trainings(trainings: List<Training>) = trainings.forEachIndexed { index, training ->
    if (index > 0) Hairline()
    Column(Modifier.together()) {
        Text(training.title ?: stringResource(nameOf(training.type)))
        Small(
            listOfNotNull(
                moment(training.from), "${training.minutes} min", training.metres?.let { "${number(it / 1000.0, 1)} km" },
                training.heart?.let { "$it bpm" }, training.kcal?.let { "${number(it.toDouble())} kcal" },
            ).joinToString(" · "),
        )
    }
}

private fun nameOf(type: Int) = when (type) {
    ExerciseSessionRecord.EXERCISE_TYPE_RUNNING, ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> R.string.sport_running
    ExerciseSessionRecord.EXERCISE_TYPE_WALKING -> R.string.sport_walking
    ExerciseSessionRecord.EXERCISE_TYPE_BIKING, ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY -> R.string.sport_cycling
    ExerciseSessionRecord.EXERCISE_TYPE_ROWING, ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE -> R.string.sport_rowing
    ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING -> R.string.sport_strength
    ExerciseSessionRecord.EXERCISE_TYPE_TENNIS -> R.string.sport_tennis
    else -> R.string.sport_other
}
