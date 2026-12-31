package io.github.jeroenzzx.libratua

import android.content.Intent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import kotlin.math.abs

@Composable
fun TrendScreen() = Page(stringResource(R.string.trends)) {
    val app = LocalContext.current.app
    val days = rememberDays()
    val today = rememberToday()
    val trainings by app.trainings.all.collectAsStateWithLifecycle()
    val weighings by app.weighings.all.collectAsStateWithLifecycle()
    if (days.isEmpty() && weighings.isEmpty()) {
        Panel { Quiet(stringResource(R.string.nothing_yet)) }
        return@Page
    }
    ReportPanel(days, trainings, weighings, today)
    MetricPanel(days, today)
    Panel(stringResource(R.string.workouts)) {
        if (trainings.isEmpty()) {
            Quiet(stringResource(R.string.no_workouts))
            return@Panel
        }
        // Weeks that end today.
        val weeks = (7 downTo 0).map { back ->
            val last = today.minusWeeks(back.toLong())
            trainings.filter { it.day(zone()) in last.minusDays(6)..last }.sumOf { it.minutes }.toDouble()
        }
        Quiet(stringResource(R.string.minutes_a_week))
        Bars(weeks, listOf(shortDate(today.minusWeeks(7)), shortDate(today)), { number(it) })
        var every by rememberSaveable { mutableStateOf(false) }
        Trainings(if (every) trainings else trainings.take(5))
        if (trainings.size > 5) QuietButton(stringResource(if (every) R.string.show_less else R.string.show_all, trainings.size), { every = !every })
    }
}

/** What changed since the stretch before, in words that can be passed on. */
@Composable
private fun ReportPanel(days: Map<LocalDate, Day>, trainings: List<Training>, weighings: List<Weighing>, today: LocalDate) =
    Panel(stringResource(R.string.report)) {
        val context = LocalContext.current
        val resources = LocalResources.current
        var length by rememberSaveable { mutableIntStateOf(7) }
        val report = remember(days, trainings, weighings, today, length) { report(days, trainings, weighings, today, length, zone()) }
        Lengths(length, listOf(7, 30)) { length = it }
        val rows = buildList {
            report.changes.forEach { change ->
                val difference = change.before?.let { change.now - it }
                val note = when {
                    difference == null -> null
                    isSame(change.metric, difference, change.before) -> stringResource(R.string.same)
                    else -> stringResource(if (difference > 0) R.string.more_than else R.string.less_than, change.metric.words(abs(difference)).removePrefix("+"))
                }
                add(Triple(stringResource(change.metric.title), change.metric.words(change.now), note))
            }
            if (report.trainings > 0 || report.minutesBefore > 0) add(
                Triple(
                    stringResource(R.string.workouts), "${report.minutes} min",
                    pluralStringResource(R.plurals.times, report.trainings, report.trainings) + " · " + stringResource(R.string.was, "${report.minutesBefore} min"),
                ),
            )
            report.kg?.let { kg -> add(Triple(stringResource(R.string.weight), kilos(kg), report.kgChange?.let { "${signed(it)} kg" })) }
        }
        if (rows.isEmpty()) {
            Quiet(stringResource(R.string.report_empty))
            return@Panel
        }
        rows.forEach { (title, value, note) -> Figure(title, value, note) }
        Small(stringResource(R.string.report_note, length))
        SecondaryButton(stringResource(R.string.share), {
            val head = resources.getString(R.string.report_head, shortDate(today.minusDays(length - 1L)), shortDate(today))
            val text = (listOf(head) + rows.map { (title, value, note) -> "$title: $value" + note?.let { " ($it)" }.orEmpty() }).joinToString("\n")
            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
        })
    }

/** Too small a difference to speak of. */
private fun isSame(metric: Metric, difference: Double, before: Double) = when (metric) {
    Metric.SKIN -> abs(difference) < 0.1
    Metric.BREATHING -> abs(difference) < 0.3
    Metric.OXYGEN, Metric.RESTING -> abs(difference) < 1
    else -> abs(difference) < abs(before) * 0.03
}

@Composable
private fun MetricPanel(days: Map<LocalDate, Day>, today: LocalDate) {
    val known = remember(days) { Metric.entries.filter { metric -> days.values.any { metric.value(it) != null } } }
    if (known.isEmpty()) return
    var chosen by rememberSaveable { mutableStateOf(known.first()) }
    val metric = chosen.takeIf { it in known } ?: known.first()
    var length by rememberSaveable { mutableIntStateOf(30) }
    Panel(stringResource(metric.title)) {
        Loose { known.forEach { Chip(stringResource(it.title), it == metric) { chosen = it } } }
        val first = today.minusDays(length - 1L)
        val dates = (0L until length).map { first.plusDays(it) }
        val spots = dates.mapIndexedNotNull { index, date -> days[date]?.let(metric.value)?.let { Spot(index.toDouble(), it) } }
        // Over a year each day apart is only noise.
        val by = if (length == 365) 7 else 1
        val line = if (by == 1) spots else spots.groupBy { it.at.toInt() / by }.map { (week, some) -> Spot(week * by + by / 2.0, some.map { it.value }.average()) }
        val below = listOf(shortDate(first), shortDate(first.plusDays(length / 2L)), shortDate(today))
        if (metric == Metric.STEPS || metric == Metric.ACTIVE) {
            val bars = arrayOfNulls<Double>((length + by - 1) / by).also { all -> line.forEach { all[it.at.toInt() / by] = it.value } }
            Bars(bars.toList(), below, metric.words())
        } else {
            val factor = if (metric == Metric.SLEEP) 60.0 else 1.0
            val decimals = if (metric == Metric.SLEEP) 1 else metric.decimals
            Lines(
                0.0, length - 1.0, line.map { it.copy(value = it.value / factor) }, below, decimals, { metric.words(it * factor) },
                gap = if (by == 1) 3.0 else 21.0,
            )
        }
        if (spots.isNotEmpty()) {
            Figure(stringResource(R.string.average), metric.words(spots.map { it.value }.average()))
            Figure(stringResource(R.string.lowest_highest), metric.words(spots.minOf { it.value }) + " – " + metric.words(spots.maxOf { it.value }))
        }
        Lengths(length) { length = it }
        if (metric == Metric.SKIN) Text(stringResource(R.string.skin_note), color = Fold.Quiet)
    }
}

private fun Metric.words(): (Double) -> String = { words(it) }
