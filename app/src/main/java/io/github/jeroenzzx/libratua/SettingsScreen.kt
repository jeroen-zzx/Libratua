package io.github.jeroenzzx.libratua

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.Year

enum class Chapter(val title: Int) {
    PROFILE(R.string.profile), BAND(R.string.band), SOURCES(R.string.sources), SHARING(R.string.sharing), PRIVACY(R.string.privacy_title),
    LOOK(R.string.look_title), BACKUP(R.string.backup), EXPLAIN(R.string.explanation)
}

/** The way deeper into the settings, for the left side of the unfolded screen. */
@Composable
fun ColumnScope.SettingsMenu(part: Chapter?, onPart: (Chapter) -> Unit) = Column(
    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),
) {
    Text(stringResource(R.string.settings), Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.headlineMedium)
    Chapter.entries.forEach { ChoiceRow(stringResource(it.title), it == (part ?: Chapter.PROFILE)) { onPart(it) } }
}

/** One [part], or on the cover screen the list of them when none is open. */
@Composable
fun SettingsScreen(part: Chapter?, onPart: (Chapter?) -> Unit) {
    val wide = isWide()
    if (part == null && !wide) return Page(stringResource(R.string.settings)) {
        Panel { Column { Chapter.entries.forEach { ChoiceRow(stringResource(it.title), false) { onPart(it) } } } }
        Small("Libratua ${BuildConfig.VERSION_NAME}")
    }
    val open = part ?: Chapter.PROFILE
    Page(stringResource(open.title)) {
        when (open) {
            Chapter.PROFILE -> ProfileSettings()
            Chapter.BAND -> BandSettings()
            Chapter.SOURCES -> Sources()
            Chapter.SHARING -> Sharing()
            Chapter.PRIVACY -> Panel {
                Quiet(stringResource(R.string.privacy))
                Hairline()
                LockRow()
            }
            Chapter.LOOK -> LookSettings()
            Chapter.BACKUP -> Backup()
            Chapter.EXPLAIN -> Explanation()
        }
        if (!wide) SecondaryButton(stringResource(R.string.back), { onPart(null) })
    }
}

@Composable
private fun ProfileSettings() {
    val context = LocalContext.current
    val app = context.app
    val before = remember { app.settings.profile.value }
    // Saveable, so folding the phone halfway does not lose what was typed.
    var height by rememberSaveable { mutableStateOf(before.heightCm?.toString().orEmpty()) }
    var year by rememberSaveable { mutableStateOf(before.birthYear?.toString().orEmpty()) }
    var goal by rememberSaveable { mutableStateOf(before.weightGoal?.let { number(it, 1) }.orEmpty()) }
    var sex by rememberSaveable { mutableStateOf(before.sex) }
    var steps by rememberSaveable { mutableIntStateOf(before.stepGoal) }
    var sleep by rememberSaveable { mutableIntStateOf(before.sleepGoal) }
    var clothes by rememberSaveable { mutableIntStateOf((before.clothes * 10).toInt()) }
    var wrong by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // Another app may know it already.
        if (height.isEmpty()) runCatching { app.health.height() }.getOrNull()?.let { if (height.isEmpty()) height = "$it" }
    }

    Panel(stringResource(R.string.body)) {
        Quiet(stringResource(R.string.profile_note))
        NumberField(stringResource(R.string.height_cm), height) { height = it }
        NumberField(stringResource(R.string.birth_year), year) { year = it }
        Quiet(stringResource(R.string.sex))
        Column { Sex.entries.forEach { ChoiceRow(stringResource(it.title), sex == it) { sex = it } } }
    }
    Panel(stringResource(R.string.goals)) {
        NumberField(stringResource(R.string.weight_goal), goal) { goal = it }
        Rail(stringResource(R.string.step_goal), steps / 500, 4..40, number(steps.toDouble())) { steps = it * 500 }
        Rail(stringResource(R.string.sleep_goal), sleep / 15, 20..40, hours(sleep)) { sleep = it * 15 }
    }
    Panel(stringResource(R.string.clothes)) {
        Quiet(stringResource(R.string.clothes_note))
        Rail(stringResource(R.string.clothes_weight), clothes, 1..40, kilos(clothes / 10.0)) { clothes = it }
    }
    if (wrong) Panel { Text(stringResource(R.string.profile_wrong), color = MaterialTheme.colorScheme.error) }
    PrimaryButton(stringResource(R.string.save), {
        // An empty field is fine, a field with something unreadable is not.
        fun read(text: String, range: ClosedRange<Double>): Double? {
            if (text.isBlank()) return null
            return text.number()?.takeIf { it in range } ?: throw NumberFormatException(text)
        }
        wrong = try {
            app.settings.save(
                Profile(
                    read(height, 80.0..260.0)?.toInt(), read(year, 1900.0..Year.now().value - 10.0)?.toInt(), sex,
                    read(goal, 30.0..300.0), steps, sleep, clothes / 10.0,
                ),
            )
            Toast.makeText(context, R.string.saved, Toast.LENGTH_SHORT).show()
            false
        } catch (_: NumberFormatException) {
            true
        }
    }, Modifier.fillMaxWidth())
}

/** Which app delivers what. The names and numbers of it can be shared, but never what was measured. */
@Composable
private fun Sources() {
    val context = LocalContext.current
    val resources = LocalResources.current
    val app = context.app
    if (!app.health.available) return Panel { Text(stringResource(R.string.health_missing)) }
    val sync by app.sync.collectAsStateWithLifecycle()
    val (open, ask) = rememberHealthDoor()
    var round by remember { mutableIntStateOf(0) }
    var kinds by remember { mutableStateOf<List<Arrived>?>(null) }
    var trouble by remember { mutableStateOf<String?>(null) }
    LifecycleResumeEffect(Unit) {
        round++
        onPauseOrDispose {}
    }
    LaunchedEffect(round, open, sync.at) {
        try {
            kinds = app.health.arrived()
            trouble = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            trouble = e.message.orEmpty()
        }
    }

    if (open == false) Panel(stringResource(R.string.connect)) {
        Quiet(stringResource(R.string.connect_note))
        PrimaryButton(stringResource(R.string.allow), ask, Modifier.fillMaxWidth())
    }
    val found = kinds.orEmpty()
    Panel(stringResource(R.string.arrived)) {
        Quiet(stringResource(R.string.sources_note, HealthStore.LOOK_BACK.toInt()))
        trouble?.let { Text(stringResource(R.string.health_failed, it), color = MaterialTheme.colorScheme.error) }
        found.forEach { kind ->
            Hairline()
            Column(Modifier.together()) {
                Text(stringResource(kind.title))
                val sources = kind.sources
                when {
                    !kind.allowed -> Small(stringResource(R.string.not_allowed))
                    sources == null -> Small(stringResource(R.string.unreadable))
                    sources.isEmpty() -> Small(stringResource(R.string.nothing))
                    else -> sources.forEach { Small(stringResource(R.string.source_line, context.nameOf(it.app), it.count, moment(it.last))) }
                }
            }
        }
        if (found.any { it.allowed }) {
            SecondaryButton(stringResource(R.string.share_overview), {
                val text = found.joinToString("\n") { kind ->
                    val from = when {
                        !kind.allowed -> resources.getString(R.string.not_allowed)
                        kind.sources == null -> resources.getString(R.string.unreadable)
                        kind.sources.isEmpty() -> resources.getString(R.string.nothing)
                        else -> kind.sources.joinToString { resources.getString(R.string.source_line, context.nameOf(it.app), it.count, moment(it.last)) }
                    }
                    "${resources.getString(kind.title)}: $from"
                }
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
            })
        }
        if (open == true) QuietButton(
            stringResource(if (sync.busy) R.string.busy else R.string.fetch_all), { if (!sync.busy) app.scope.launch { app.sync(everything = true) } },
        )
    }
}

/** The name of an app, or of its package when it is not on this phone or keeps itself hidden. */
fun Context.nameOf(app: String): String = try {
    packageManager.getApplicationLabel(packageManager.getApplicationInfo(app, 0)).toString()
} catch (_: PackageManager.NameNotFoundException) {
    app
}

@Composable
private fun Sharing() = Panel {
    val context = LocalContext.current
    val app = context.app
    val on by app.settings.share.collectAsStateWithLifecycle()
    val ask = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
        if (granted.containsAll(HealthStore.WRITING)) {
            app.settings.share(true)
            app.scope.launch { app.sync() }
        } else {
            Toast.makeText(context, R.string.health_denied, Toast.LENGTH_LONG).show()
        }
    }
    ToggleRow(stringResource(R.string.share_weight), on, stringResource(R.string.share_weight_note)) {
        if (!it) app.settings.share(false)
        else if (!app.health.available) Toast.makeText(context, R.string.health_missing, Toast.LENGTH_LONG).show()
        else ask.launch(HealthStore.WRITING)
    }
    Hairline()
    val band by app.settings.shareBand.collectAsStateWithLifecycle()
    val askBand = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
        if (granted.containsAll(HealthStore.WRITING_BAND)) {
            app.settings.shareBand(true)
            // What is here already goes along, as far as the band itself remembers.
            app.scope.launch { app.shareBand(app.band.days.all.value.take(Band.DAYS + 1).mapTo(HashSet()) { it.date }) }
        } else {
            Toast.makeText(context, R.string.health_denied, Toast.LENGTH_LONG).show()
        }
    }
    ToggleRow(stringResource(R.string.share_band), band, stringResource(R.string.share_band_note)) {
        if (!it) app.settings.shareBand(false)
        else if (!app.health.available) Toast.makeText(context, R.string.health_missing, Toast.LENGTH_LONG).show()
        else askBand.launch(HealthStore.WRITING_BAND)
    }
}

@Composable
private fun Backup() = Panel {
    val context = LocalContext.current
    val resources = LocalResources.current
    val app = context.app
    var busy by remember { mutableStateOf(false) }
    var result by rememberSaveable { mutableStateOf<String?>(null) }

    fun run(work: () -> String) {
        busy = true
        result = null
        app.scope.launch {
            result = try {
                withContext(Dispatchers.IO) { work() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                resources.getString(R.string.file_failed)
            }
            busy = false
        }
    }

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) run {
            checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(app.backup().toByteArray()) }
            resources.getString(R.string.backed_up)
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) run {
            val text = checkNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes().decodeToString() }
            val (weighings, days) = app.restore(text)
            resources.getString(R.string.restored, weighings, days)
        }
    }
    Quiet(stringResource(R.string.backup_note))
    if (busy) Text(stringResource(R.string.busy)) else {
        SecondaryButton(stringResource(R.string.backup_make), { create.launch("libratua-${LocalDate.now()}.json") }, Modifier.fillMaxWidth())
        SecondaryButton(stringResource(R.string.backup_open), { open.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth())
    }
    result?.let { Text(it, Modifier.announced()) }
}
