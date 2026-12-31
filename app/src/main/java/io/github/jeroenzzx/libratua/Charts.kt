package io.github.jeroenzzx.libratua

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.abs
import kotlin.math.roundToInt

// Words for numbers ---------------------------------------------------------------------------------------------------

fun number(value: Double, decimals: Int = 0): String = "%,.${decimals}f".format(value).let { if (it.trim('-', '0', '.', ',').isEmpty()) it.removePrefix("-") else it }
fun signed(value: Double, decimals: Int = 1) = number(value, decimals).let { if (it.any { char -> char in '1'..'9' } && value > 0) "+$it" else it }
fun kilos(kg: Double) = "${number(kg, 1)} kg"
fun hours(minutes: Int) = "%d:%02d".format(minutes / 60, minutes % 60)
fun moment(at: Instant): String = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).format(at.atZone(zone()))
fun moment(at: Long): String = moment(Instant.ofEpochMilli(at))
fun clock(at: Long): String = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(Instant.ofEpochMilli(at).atZone(zone()))
fun shortDate(date: LocalDate): String = DateTimeFormatter.ofPattern("d MMM").format(date)
fun String.number() = trim().replace(',', '.').toDoubleOrNull()?.takeIf(Double::isFinite)

/** A value of this kind with its unit. */
fun Metric.words(value: Double): String = when (this) {
    Metric.SLEEP -> hours(value.roundToInt())
    Metric.STEPS, Metric.STRESS -> number(value)
    Metric.ACTIVE -> "${number(value)} kcal"
    Metric.RESTING -> "${number(value)} bpm"
    Metric.VARIABILITY -> "${number(value)} ms"
    Metric.OXYGEN -> "${number(value)}%"
    Metric.BREATHING -> "${number(value, 1)}/min"
    Metric.SKIN -> "${signed(value)} °C"
}

// Small parts ---------------------------------------------------------------------------------------------------------

@Composable
fun Quiet(text: String, modifier: Modifier = Modifier) = Text(text, modifier, color = Fold.Quiet)

@Composable
fun Small(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, color = Fold.Quiet, style = MaterialTheme.typography.bodySmall)

@Composable
fun Loose(content: @Composable () -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }

/** A label with its value. */
@Composable
fun Figure(title: String, value: String, note: String? = null) =
    Row(Modifier.fillMaxWidth().together(), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Quiet(title)
            if (note != null) Small(note)
        }
        Text(value, style = MaterialTheme.typography.titleLarge)
    }

/** How far something is, as words with a bronze gauge under them. */
@Composable
fun Progress(title: String, value: String, part: Float) = Column(Modifier.together(), Arrangement.spacedBy(6.dp)) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp)) {
        Quiet(title, Modifier.weight(1f))
        Text(value)
    }
    Gauge(part.coerceIn(0f, 1f))
}

/** A score, large, with what it is made of. */
@Composable
fun ColumnScope.ScoreParts(score: Score, word: String) {
    Row(Modifier.together(), Arrangement.spacedBy(14.dp), Alignment.Bottom) {
        Text("${score.total}", style = MaterialTheme.typography.displayLarge)
        Text(word, Modifier.weight(1f).padding(bottom = 14.dp), style = MaterialTheme.typography.titleMedium)
    }
    score.parts.forEach { Progress(stringResource(it.title), "${it.points}", it.points / 100f) }
}

@Composable
fun NumberField(label: String, value: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) = OutlinedTextField(
    value, onChange, modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
)

/** What a colour in a chart stands for. */
@Composable
fun Key(text: String, colour: Color, thick: Dp = 2.dp) =
    Row(Modifier.padding(end = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Box(Modifier.size(20.dp, thick).background(colour))
        Small(text)
    }

/** Seven days, a month, a quarter or a year. */
@Composable
fun Lengths(chosen: Int, lengths: List<Int> = listOf(30, 90, 365), onChoose: (Int) -> Unit) = Loose {
    lengths.forEach { days ->
        val title = when (days) {
            7 -> R.string.week
            30 -> R.string.month
            90 -> R.string.quarter
            else -> R.string.year
        }
        Chip(stringResource(title), chosen == days) { onChoose(days) }
    }
}

// Charts --------------------------------------------------------------------------------------------------------------

/** Round values from under [low] to over [high], at most six, with at least [least] between the ends. */
fun scale(low: Int, high: Int, least: Int = 1): List<Int> {
    val range = maxOf(high - low, least)
    var step = 1
    while (true) {
        for (base in listOf(1, 2, 5)) {
            val by = base * step
            val from = Math.floorDiv(low, by) * by
            val to = -Math.floorDiv(-maxOf(high, low + range), by) * by
            if ((to - from) / by <= 5) return (from..to step by).toList()
        }
        step *= 10
    }
}

/**
 * Room to draw in, with the values of the lines that lie across it on the left, from low to high, and [below] what goes from
 * left to right. A screen reader only says what it is [about].
 */
@Composable
fun Graph(marks: List<String>, height: Dp, below: List<String>, about: String, draw: DrawScope.() -> Unit) {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.bodySmall.copy(color = Fold.Quiet)
    val density = LocalDensity.current
    val words = remember(marks, style, density) { marks.map { measurer.measure(it, style, maxLines = 1) } }
    val room = with(density) { words.maxOf { it.size.width }.toDp() } + 10.dp
    val half = with(density) { words.maxOf { it.size.height }.toDp() } / 2
    // Large letters get higher lines, so the values never touch.
    val high = maxOf(height, half * 2.2f * marks.size)
    Column(Modifier.clearAndSetSemantics { contentDescription = about }) {
        Canvas(Modifier.fillMaxWidth().height(high + half * 2)) {
            val left = room.toPx()
            val edge = half.toPx()
            fun across(index: Int) = 1 - index / (marks.size - 1).coerceAtLeast(1).toFloat()
            inset(left, edge, 0f, edge) {
                marks.indices.forEach {
                    val y = size.height * across(it)
                    drawLine(Fold.Rim, Offset(0f, y), Offset(size.width, y))
                }
                draw()
            }
            words.forEachIndexed { index, word ->
                val y = edge + (size.height - 2 * edge) * across(index)
                drawText(word, topLeft = Offset(left - 10.dp.toPx() - word.size.width, y - word.size.height / 2f))
            }
        }
        if (below.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(start = room), Arrangement.SpaceBetween) {
            below.forEach { Text(it, style = style) }
        }
    }
}

@Composable
private fun about(values: List<String>) =
    if (values.isEmpty()) stringResource(R.string.nothing) else stringResource(R.string.chart_about, values.first(), values.last())

/** A bar for each day, with a line at the [goal]. [unit] is how much of a value makes one on the scale. */
@Composable
fun Bars(values: List<Double?>, below: List<String>, words: (Double) -> String, goal: Double? = null, unit: Double = 1.0) {
    val marks = scale(0, (maxOf(values.maxOfOrNull { it ?: 0.0 } ?: 0.0, goal ?: 0.0) / unit).roundToInt().coerceAtLeast(1))
    Graph(marks.map { if (unit == 60.0) "$it:00" else number(it * unit) }, 130.dp, below, about(values.filterNotNull().map(words))) {
        val top = (marks.last() * unit).toFloat()
        val step = size.width / values.size
        values.forEachIndexed { index, value ->
            if (value == null || value <= 0) return@forEachIndexed
            val height = size.height * value.toFloat() / top
            drawRoundRect(
                Fold.Bronze, Offset(index * step + step * 0.18f, size.height - height), Size(step * 0.64f, height),
                CornerRadius(minOf(3.dp.toPx(), step * 0.3f)), alpha = if (index == values.lastIndex) 1f else 0.7f,
            )
        }
        goal?.let { dashed(size.height * (1 - it.toFloat() / top)) }
    }
}

private fun DrawScope.dashed(y: Float) = drawLine(
    Fold.Sand.copy(alpha = 0.6f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx(),
    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())),
)

/** A point in a line chart: [at] is anything that goes up from left to right. */
data class Spot(val at: Double, val value: Double)

/**
 * A bronze [line] with loose [spots] around it, a band for what is [usual] and a dashed one for the [goal]. The line breaks
 * where nothing was known for longer than [gap].
 */
@Composable
fun Lines(
    from: Double, to: Double, line: List<Spot>, below: List<String>, decimals: Int, words: (Double) -> String,
    spots: List<Spot> = emptyList(), goal: Double? = null, usual: ClosedFloatingPointRange<Double>? = null, gap: Double = Double.MAX_VALUE,
) {
    val all = (line + spots).map { it.value } + listOfNotNull(goal)
    if (all.isEmpty()) return Quiet(stringResource(R.string.nothing_yet))
    val fine = if (decimals == 0) 1.0 else 10.0
    val marks = scale(Math.floor(all.min() * fine).toInt(), Math.ceil(all.max() * fine).toInt(), if (decimals == 0) 5 else 10)
    Graph(marks.map { number(it / fine, decimals) }, 170.dp, below, about(line.map { words(it.value) })) {
        val low = marks.first() / fine
        val high = marks.last() / fine
        fun place(spot: Spot) = Offset(
            (size.width * (spot.at - from) / (to - from).coerceAtLeast(1e-9)).toFloat(),
            (size.height * (1 - (spot.value - low) / (high - low))).toFloat(),
        )
        usual?.let {
            val top = place(Spot(from, it.endInclusive.coerceAtMost(high))).y
            val bottom = place(Spot(from, it.start.coerceAtLeast(low))).y
            if (bottom > top) drawRect(Fold.Lit, Offset(0f, top), Size(size.width, bottom - top))
        }
        goal?.let { dashed(place(Spot(from, it)).y) }
        spots.forEach { drawCircle(Fold.Quiet, 2.2.dp.toPx(), place(it), alpha = 0.7f) }
        val path = Path()
        line.forEachIndexed { index, spot ->
            val at = place(spot)
            val alone = index == 0 || spot.at - line[index - 1].at > gap
            if (alone) path.moveTo(at.x, at.y) else path.lineTo(at.x, at.y)
            if (alone && (index == line.lastIndex || line[index + 1].at - spot.at > gap)) drawCircle(Fold.Bronze, 2.5.dp.toPx(), at)
        }
        drawPath(path, Fold.Bronze, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** The lowest and highest heart rate for each hour of a day. */
@Composable
fun Hours(hours: List<Hour>) {
    val marks = scale(hours.minOf { it.lowest }, hours.maxOf { it.highest }, 20)
    val low = hours.minOf { it.lowest }
    val high = hours.maxOf { it.highest }
    Graph(marks.map { "$it" }, 130.dp, listOf("0", "6", "12", "18", "24"), stringResource(R.string.hours_about, low, high)) {
        val step = size.width / 24
        fun y(value: Int) = size.height * (1 - (value - marks.first()) / (marks.last() - marks.first()).toFloat())
        hours.forEach {
            val x = it.from.atZone(zone()).hour * step
            val top = y(it.highest)
            drawRoundRect(
                Fold.Bronze, Offset(x + step * 0.25f, top), Size(step * 0.5f, maxOf(y(it.lowest) - top, 3.dp.toPx())),
                CornerRadius(step * 0.25f),
            )
        }
    }
}

val Phase.colour get() = when (this) {
    Phase.AWAKE -> Fold.Sand
    Phase.REM -> Fold.Champagne
    Phase.LIGHT -> Color(0xFF7C7D84)
    Phase.DEEP -> Fold.Bronze
    Phase.ASLEEP -> Fold.Smoke
}

val Phase.title get() = when (this) {
    Phase.AWAKE -> R.string.phase_awake
    Phase.REM -> R.string.phase_rem
    Phase.LIGHT -> R.string.phase_light
    Phase.DEEP -> R.string.phase_deep
    Phase.ASLEEP -> R.string.phase_asleep
}

/** A night as steps down from awake to deep. */
@Composable
fun Hypnogram(night: Night) {
    val rows = listOf(Phase.DEEP, Phase.LIGHT, Phase.REM, Phase.AWAKE)
    val names = rows.map { stringResource(it.title) }
    val about = stringResource(R.string.night_about, clock(night.from), clock(night.to), hours(night.asleep))
    Graph(names, 120.dp, listOf(clock(night.from), clock((night.from + night.to) / 2), clock(night.to)), about) {
        val length = (night.to - night.from).coerceAtLeast(1).toFloat()
        val thick = 9.dp.toPx()
        var before: Offset? = null
        night.stages.forEach { stage ->
            val row = rows.indexOf(if (stage.phase == Phase.ASLEEP) Phase.LIGHT else stage.phase)
            val y = size.height * (1 - row / (rows.size - 1f))
            val left = size.width * (stage.from - night.from) / length
            val right = size.width * (stage.to - night.from) / length
            before?.let { if (abs(it.y - y) > 1 && left - it.x < 2.dp.toPx()) drawLine(Fold.Smoke, it, Offset(left, y), 1.dp.toPx()) }
            drawRoundRect(stage.phase.colour, Offset(left, y - thick / 2), Size(maxOf(right - left, 1.dp.toPx()), thick), CornerRadius(2.dp.toPx()))
            before = Offset(right, y)
        }
    }
}
