package io.github.jeroenzzx.libratua

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.abs

@Composable
fun SleepScreen() = Page(stringResource(R.string.sleep)) {
    val profile by LocalContext.current.app.settings.profile.collectAsStateWithLifecycle()
    val days = rememberDays()
    val today = rememberToday()
    val nights = remember(days) { days.values.filter { it.night != null }.map { it.date }.sorted() }
    if (nights.isEmpty()) {
        Panel { Quiet(stringResource(R.string.no_nights)) }
        return@Page
    }
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val date = chosen?.let(LocalDate::parse)?.takeIf { it in nights } ?: nights.last()
    val night = days.getValue(date).night!!
    val index = nights.indexOf(date)

    Panel(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).format(date)) {
        sleepScore(days, date, profile.sleepGoal, zone())?.let { score ->
            ScoreParts(
                score, stringResource(if (score.total >= 80) R.string.sleep_good else if (score.total >= 60) R.string.sleep_middling else R.string.sleep_poor),
            )
            Hairline()
        }
        Figure(stringResource(R.string.asleep), hours(night.asleep), stringResource(R.string.from_to, clock(night.from), clock(night.to)))
        if (night.stages.isNotEmpty()) {
            Hypnogram(night)
            val light = night.asleep - (night.deep ?: 0) - (night.rem ?: 0)
            listOf(Phase.DEEP to night.deep, Phase.REM to night.rem, Phase.LIGHT to light, Phase.AWAKE to night.awake).forEach { (phase, minutes) ->
                if (minutes != null) Progress(stringResource(phase.title), hours(minutes), minutes / (night.asleep + (night.awake ?: 0)).coerceAtLeast(1).toFloat())
            }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            if (index > 0) QuietButton(stringResource(R.string.night_before), { chosen = nights[index - 1].toString() })
            if (index < nights.lastIndex) QuietButton(stringResource(R.string.night_after), { chosen = nights[index + 1].toString() })
        }
    }
    Panel(stringResource(R.string.debt)) {
        when (val debt = sleepDebt(days, today, profile.sleepGoal)) {
            null -> Quiet(stringResource(R.string.debt_unknown))
            0 -> Text(stringResource(R.string.debt_none))
            else -> {
                Text(hours(debt), style = MaterialTheme.typography.displayLarge)
                Quiet(stringResource(R.string.debt_note, hours(profile.sleepGoal)))
            }
        }
    }
    Panel(stringResource(R.string.last_two_weeks)) {
        val two = (13L downTo 0).map { today.minusDays(it) }
        val asleep = two.map { days[it]?.night?.asleep?.toDouble() }
        Bars(asleep, listOf(shortDate(two.first()), shortDate(two[7]), shortDate(two.last())), { hours(it.toInt()) }, profile.sleepGoal.toDouble(), 60.0)
        asleep.filterNotNull().takeIf { it.isNotEmpty() }?.let { Figure(stringResource(R.string.average), hours(it.average().toInt())) }
        usualBedtime(days, today, zone())?.let { usual ->
            val time = java.time.LocalTime.of((usual / 60 + 12) % 24, usual % 60)
            val off = two.mapNotNull { days[it]?.night }.map { abs(bedtime(it, zone()) - usual) }
            Figure(
                stringResource(R.string.usual_bedtime), DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(time),
                off.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.bedtime_off, it.average().toInt()) },
            )
        }
    }
    Small(stringResource(R.string.sleep_note))
}
