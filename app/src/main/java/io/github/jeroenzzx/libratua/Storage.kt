package io.github.jeroenzzx.libratua

import android.app.Application
import android.content.Context
import android.util.AtomicFile
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

/** What the scale found last, and whether it was [kept]. */
data class Outcome(val weighing: Weighing, val kept: Boolean)

/** How the last look into Health Connect went. */
data class Sync(val busy: Boolean = false, val at: Long? = null, val trouble: String? = null)

class LibratuaApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val settings by lazy { Settings(this) }
    val health by lazy { HealthStore(this) }

    val weighings by lazy { Kept(File(filesDir, "weighings.json"), Weighing::toJson, Weighing::from) { it.at } }
    val days by lazy { Kept(File(filesDir, "days.json"), Day::toJson, ::dayFrom) { it.date } }
    val trainings by lazy { Kept(File(filesDir, "trainings.json"), Training::toJson, ::trainingFrom) { it.id } }

    val band by lazy { BandKeeper(this) }

    override fun onCreate() {
        super.onCreate()
        BandJob.plan(this)
    }

    // Weighing. Kept outside the screen, which folding rebuilds.
    val weigher = Weigher()
    private val outcomeState = MutableStateFlow<Outcome?>(null)
    val outcome: StateFlow<Outcome?> = outcomeState

    fun heard(frame: Frame) {
        val before = weigher.step.value
        weigher.take(frame)
        val step = weigher.step.value
        if (step == before) return
        if (step !is Step.Done) {
            outcomeState.value = null
            return
        }
        val now = System.currentTimeMillis()
        val weighing = Weighing(now, step.kg, step.ohm)
        if (isOwner(step.kg, weighings.all.value, now)) keep(weighing) else outcomeState.value = Outcome(weighing, false)
    }

    fun keep(weighing: Weighing) {
        weighings.save(listOf(weighing.copy(inHealth = false)))
        outcomeState.value = Outcome(weighing, true)
        scope.launch { attempt { share() } }
    }

    /** Changes a weighing that is not kept yet. */
    fun dress(weighing: Weighing) {
        outcomeState.value = Outcome(weighing, false)
    }

    /** A weight that was typed in, such as from another scale. */
    fun keepTyped(kg: Double) {
        weighings.save(listOf(Weighing(System.currentTimeMillis(), kg)))
        scope.launch { attempt { share() } }
    }

    fun clearOutcome() {
        outcomeState.value = null
        weigher.clear()
    }

    fun remove(weighing: Weighing) {
        weighings.remove(weighing.at)
        if (weighing.from != null) settings.removed += weighing.at
        else scope.launch { attempt { health.delete(weighing) } }
    }

    // Health Connect.
    private val syncState = MutableStateFlow(Sync())
    val sync: StateFlow<Sync> = syncState
    private val oneAtATime = Mutex()

    private suspend fun attempt(work: suspend () -> Unit) = try {
        work()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("Libratua", "Health Connect", e)
        e.message ?: e.javaClass.simpleName
    }

    /** Hands over the own weighings that are still waiting. */
    private suspend fun share() {
        if (!settings.share.value || !health.canWrite()) return
        weighings.all.value.filter { it.from == null && !it.inHealth }.forEach { weighing ->
            health.write(weighing, bodyOf(weighing, settings.profile.value, zone())?.fat)
            // Only if it was not removed or changed in the meantime.
            if (weighing in weighings.all.value) weighings.save(listOf(weighing.copy(inHealth = true)))
        }
    }

    /**
     * Fetches the last two weeks, because a band may deliver late. The first time, or when asked for [everything], it goes as
     * far back as Health Connect lets it.
     */
    suspend fun sync(everything: Boolean = false) = oneAtATime.withLock {
        if (!health.available || !health.canRead()) return@withLock
        syncState.value = syncState.value.copy(busy = true)
        val today = LocalDate.now()
        val whole = everything || settings.fetched != health.reach()
        val first = today.minusDays(if (whole) health.reach() - 1L else 13L)
        val trouble = attempt {
            withContext(Dispatchers.Default) {
                val known = days.all.value.associateBy { it.date }
                val own = band.days.all.value.associateBy { it.date }
                days.save(
                    health.days(first).filter { !it.isEmpty }.map { found ->
                        val day = found.with(dayOf(own, found.date, zone())).over(known[found.date])
                        // Without this a phone would win again once the band has forgotten the day.
                        val steps = listOfNotNull(day.steps, known[day.date]?.steps).maxOrNull()
                        day.copy(steps = steps)
                    },
                )
                val old = trainings.all.value.associateBy { it.id }
                val found = health.trainings(first, old)
                val from = first.atStartOfDay(zone()).toInstant().toEpochMilli()
                trainings.save(found, if (health.canReadTrainings()) goneTrainings(old.values, found, from) else emptySet())
                weighings.save(newWeighings(weighings.all.value, health.weighings(first), settings.removed))
            }
            settings.fetched = health.reach()
            share()
        }
        syncState.value = Sync(false, if (trouble == null) System.currentTimeMillis() else syncState.value.at, trouble)
    }

    // The band.

    /** Works out the days anew that the band said something about. */
    suspend fun bandChanged(dates: Set<LocalDate>) {
        if (dates.isEmpty()) return
        withContext(Dispatchers.Default) {
            val own = band.days.all.value.associateBy { it.date }
            val known = days.all.value.associateBy { it.date }
            days.save(dates.mapNotNull { date -> dayOf(own, date, zone())?.let { (known[date] ?: Day(date)).with(it) } })
        }
        shareBand(dates)
    }

    suspend fun shareBand(dates: Set<LocalDate>) {
        if (!settings.shareBand.value || !health.available) return
        attempt { if (health.canWriteBand()) health.write(band.days.all.value.filter { it.date in dates }) }
    }

    /** Both at once, for when someone opens the app or asks for it. */
    fun refresh(asked: Boolean = false) {
        scope.launch { sync() }
        val old = System.currentTimeMillis() - (settings.bandAt ?: 0) > 15 * 60_000
        if (!band.now.value.busy && (asked || old)) scope.launch { band.fetch() }
    }
}

val Context.app get() = applicationContext as LibratuaApp

fun zone(): java.time.ZoneId = java.time.ZoneId.systemDefault()

/** A list in one file, each thing in it known by its key. */
class Kept<K : Comparable<K>, T>(
    private val file: File, private val write: (T) -> JSONObject, private val read: (JSONObject) -> T, private val key: (T) -> K,
) {
    private val state = MutableStateFlow(load())

    /** The latest first. */
    val all: StateFlow<List<T>> = state

    private fun load(): List<T> {
        if (!file.exists()) return emptyList()
        return try {
            readAll(JSONArray(AtomicFile(file).readFully().decodeToString()))
        } catch (e: Exception) {
            // Out of the way, but not gone, so a later version may still read it.
            Log.e("Libratua", "Cannot read ${file.name}", e)
            file.copyTo(File(file.path + ".unreadable"), overwrite = true)
            emptyList()
        }
    }

    fun readAll(json: JSONArray): List<T> = List(json.length()) { read(json.getJSONObject(it)) }.sortedByDescending(key)

    fun toJson() = JSONArray(state.value.map(write))

    fun save(things: List<T>) = save(things, emptySet())

    @Synchronized
    fun save(things: List<T>, gone: Set<K>) {
        if (things.isEmpty() && gone.isEmpty()) return
        val keys = things.mapTo(HashSet(gone), key)
        val next = (state.value.filter { key(it) !in keys } + things).sortedByDescending(key)
        if (next == state.value) return
        file.writeSafely(JSONArray(next.map(write)).toString())
        state.value = next
    }

    fun remove(what: K) = save(emptyList(), setOf(what))
}

fun File.writeSafely(text: String) {
    val file = AtomicFile(this)
    val stream = file.startWrite()
    try {
        stream.write(text.toByteArray())
        file.finishWrite(stream)
    } catch (e: Exception) {
        file.failWrite(stream)
        throw e
    }
}

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val profileState = MutableStateFlow(
        prefs.getString("profile", null)?.let { runCatching { Profile.from(JSONObject(it)) }.getOrNull() } ?: Profile(),
    )
    val profile: StateFlow<Profile> = profileState

    fun save(profile: Profile) {
        prefs.edit { putString("profile", profile.toJson().toString()) }
        profileState.value = profile
    }

    /** Whether own weighings go to Health Connect. */
    private val shareState = MutableStateFlow(prefs.getBoolean("share", false))
    val share: StateFlow<Boolean> = shareState

    fun share(on: Boolean) {
        prefs.edit { putBoolean("share", on) }
        shareState.value = on
    }

    /** Whether everything the band measures goes there too. */
    private val shareBandState = MutableStateFlow(prefs.getBoolean("shareBand", false))
    val shareBand: StateFlow<Boolean> = shareBandState

    fun shareBand(on: Boolean) {
        prefs.edit { putBoolean("shareBand", on) }
        shareBandState.value = on
    }

    private val bandState = MutableStateFlow(
        prefs.getString("bandAddress", null)?.let { Chosen(prefs.getString("bandName", null).orEmpty(), it) },
    )
    val band: StateFlow<Chosen?> = bandState

    fun choose(band: Chosen?) {
        prefs.edit { putString("bandAddress", band?.address).putString("bandName", band?.name) }
        bandState.value = band
    }

    /** Whether the band is also fetched while the app is closed. */
    private val backgroundState = MutableStateFlow(prefs.getBoolean("background", true))
    val background: StateFlow<Boolean> = backgroundState

    fun background(on: Boolean) {
        prefs.edit { putBoolean("background", on) }
        backgroundState.value = on
    }

    /** When everything new was last fetched from the band. */
    var bandAt: Long?
        get() = prefs.getLong("bandAt", 0).takeIf { it > 0 }
        set(value) = prefs.edit { putLong("bandAt", value ?: 0) }

    /** What the band said it measures by itself. */
    var habits: Habits?
        get() = prefs.getString("habits", null)?.split(",")?.map { it.toInt() }
            ?.let { (heart, stress, oxygen, variability) -> Habits(heart, stress > 0, oxygen > 0, variability > 0) }
        set(value) = prefs.edit {
            putString("habits", value?.run { listOf(heart, if (stress) 1 else 0, if (oxygen) 1 else 0, if (variability) 1 else 0).joinToString(",") })
        }

    var lock: Boolean
        get() = prefs.getBoolean("lock", false)
        set(value) = prefs.edit { putBoolean("lock", value) }

    var welcomed: Boolean
        get() = prefs.getBoolean("welcomed", false)
        set(value) = prefs.edit { putBoolean("welcomed", value) }

    /** How many days back everything was fetched once, or 0. */
    var fetched: Int
        get() = prefs.getInt("fetched", 0)
        set(value) = prefs.edit { putInt("fetched", value) }

    /** Weighings of other apps that were removed here, so they stay away. */
    var removed: Set<Long>
        get() = prefs.getStringSet("removed", null).orEmpty().mapTo(HashSet()) { it.toLong() }
        set(value) = prefs.edit { putStringSet("removed", value.mapTo(HashSet()) { "$it" }) }
}

/** Everything in one text, to keep somewhere else. */
fun LibratuaApp.backup(): String = JSONObject().put("app", "libratua").put("version", 1)
    .put("profile", settings.profile.value.toJson()).put("weighings", weighings.toJson()).put("days", days.toJson())
    .put("trainings", trainings.toJson()).toString()

/** Adds what is in a [backup]. What is here already wins. Gives the number of weighings and days that are new. */
fun LibratuaApp.restore(text: String): Pair<Int, Int> {
    val json = JSONObject(text)
    require(json.optString("app") == "libratua")
    // All of it is read before anything is saved, so half a file changes nothing.
    val weights = weighings.readAll(json.getJSONArray("weighings"))
    val old = days.readAll(json.getJSONArray("days"))
    val workouts = trainings.readAll(json.getJSONArray("trainings"))
    val profile = Profile.from(json.getJSONObject("profile"))

    val here = weighings.all.value.mapTo(HashSet()) { it.at }
    val known = days.all.value.associateBy { it.date }
    val newWeights = weights.filter { it.at !in here }
    weighings.save(newWeights)
    days.save(old.map { known[it.date]?.over(it) ?: it })
    val done = trainings.all.value.mapTo(HashSet()) { it.app to it.from }
    trainings.save(workouts.filter { it.app to it.from !in done }.map { it.copy(id = RESTORED + it.id.removePrefix(RESTORED)) })
    if (settings.profile.value == Profile()) settings.save(profile)
    return newWeights.size to old.count { it.date !in known }
}
