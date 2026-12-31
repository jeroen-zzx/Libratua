package io.github.jeroenzzx.libratua

import android.content.Context
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.HeightRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateGroupByDurationRequest
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Length
import androidx.health.connect.client.units.Mass
import androidx.health.connect.client.units.Percentage
import kotlinx.coroutines.CancellationException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.Period
import kotlin.math.roundToInt
import kotlin.reflect.KClass

/** What one app put into Health Connect of one kind. [app] is the name of its package. */
data class Source(val app: String, val count: Int, val last: Instant)

/** [sources] is null when it could not be read. */
data class Arrived(val title: Int, val allowed: Boolean, val sources: List<Source>?)

/** Counts what came from which app, the most recent first. */
fun sourcesOf(records: List<Pair<String, Instant>>): List<Source> = records.groupBy({ it.first }, { it.second })
    .map { (app, times) -> Source(app, times.size, times.max()) }.sortedByDescending { it.last }

/** The heart rate during one hour. */
data class Hour(val from: Instant, val lowest: Int, val highest: Int)

/** The hours of the band and those [others] measured, as one. */
fun hoursOf(day: BandDay?, zone: java.time.ZoneId, others: List<Hour>): List<Hour> {
    val own = day?.beats.orEmpty().entries.groupBy({ it.key / 60 }, { it.value })
        .map { (hour, beats) -> Hour(Instant.ofEpochMilli(moment(day!!.date, hour * 60, zone)), beats.min(), beats.max()) }
    return (own + others).groupBy { it.from }.map { (from, some) -> Hour(from, some.minOf { it.lowest }, some.maxOf { it.highest }) }
        .sortedBy { it.from }
}

/** Reads what other apps brought, and writes nothing but own weighings and what the own band measured. */
class HealthStore(private val context: Context) {
    private val client by lazy { HealthConnectClient.getOrCreate(context) }

    val available get() = HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE

    private fun has(feature: Int) =
        client.features.getFeatureStatus(feature) == HealthConnectFeatures.FEATURE_STATUS_AVAILABLE

    private suspend fun granted() = if (available) client.permissionController.getGrantedPermissions() else emptySet()

    private class Kind<T : Record>(val title: Int, val type: KClass<T>, val end: (T) -> Instant) {
        val permission = HealthPermission.getReadPermission(type)
    }

    private val kinds: List<Kind<*>> by lazy {
        listOfNotNull(
            Kind(R.string.steps, StepsRecord::class) { it.endTime },
            Kind(R.string.sleep, SleepSessionRecord::class) { it.endTime },
            Kind(R.string.heart_rate, HeartRateRecord::class) { it.endTime },
            Kind(R.string.resting_heart_rate, RestingHeartRateRecord::class) { it.time },
            Kind(R.string.variability, HeartRateVariabilityRmssdRecord::class) { it.time },
            Kind(R.string.oxygen, OxygenSaturationRecord::class) { it.time },
            Kind(R.string.breathing, RespiratoryRateRecord::class) { it.time },
            Kind(R.string.skin_temperature, SkinTemperatureRecord::class) { it.endTime }
                .takeIf { has(HealthConnectFeatures.FEATURE_SKIN_TEMPERATURE) },
            Kind(R.string.workouts, ExerciseSessionRecord::class) { it.endTime },
            Kind(R.string.distance, DistanceRecord::class) { it.endTime },
            Kind(R.string.active_calories, ActiveCaloriesBurnedRecord::class) { it.endTime },
            Kind(R.string.total_calories, TotalCaloriesBurnedRecord::class) { it.endTime },
            Kind(R.string.weight, WeightRecord::class) { it.time },
            Kind(R.string.fat, BodyFatRecord::class) { it.time },
            Kind(R.string.height, HeightRecord::class) { it.time },
        )
    }

    private val history = HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY

    /** Everything to read, and the past from before this app was here. */
    val reading: Set<String>
        get() = kinds.mapTo(HashSet()) { it.permission }
            .apply { if (has(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY)) add(history) }

    suspend fun canRead() = granted().any { it in reading }
    suspend fun canReadAll() = granted().containsAll(reading)
    suspend fun canReadTrainings() = may<ExerciseSessionRecord>(granted())
    suspend fun canWrite() = granted().containsAll(WRITING)

    /** How many days back this app may look. */
    suspend fun reach() = if (history in granted()) 365 else 30

    private inline fun <reified T : Record> may(granted: Set<String>) = HealthPermission.getReadPermission(T::class) in granted

    private suspend fun <T : Record> all(type: KClass<T>, range: TimeRangeFilter): List<T> {
        val found = mutableListOf<T>()
        var page: String? = null
        do {
            val answer = client.readRecords(ReadRecordsRequest(type, range, pageToken = page))
            found += answer.records
            page = answer.pageToken
        } while (!page.isNullOrEmpty())
        return found
    }

    private suspend inline fun <reified T : Record> ifAllowed(granted: Set<String>, range: TimeRangeFilter): List<T> =
        if (may<T>(granted)) all(T::class, range) else emptyList()

    /** Every day from [first] up to today. */
    suspend fun days(first: LocalDate): List<Day> {
        val zone = zone()
        val today = LocalDate.now()
        val granted = granted()
        val range = TimeRangeFilter.between(first.atStartOfDay(), today.plusDays(1).atStartOfDay())
        // The first night began the evening before.
        val nightRange = TimeRangeFilter.between(first.minusDays(1).atStartOfDay(), today.plusDays(1).atStartOfDay())
        // Health Connect itself sees to it that steps of a phone and a band don't count twice.
        val metrics = buildSet {
            if (may<StepsRecord>(granted)) add(StepsRecord.COUNT_TOTAL)
            if (may<DistanceRecord>(granted)) add(DistanceRecord.DISTANCE_TOTAL)
            if (may<ActiveCaloriesBurnedRecord>(granted)) add(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL)
            if (may<RestingHeartRateRecord>(granted)) add(RestingHeartRateRecord.BPM_AVG)
            if (may<HeartRateRecord>(granted)) addAll(listOf(HeartRateRecord.BPM_MIN, HeartRateRecord.BPM_MAX))
        }
        val totals = if (metrics.isEmpty()) emptyMap() else {
            client.aggregateGroupByPeriod(AggregateGroupByPeriodRequest(metrics, range, Period.ofDays(1)))
                .associate { it.startTime.toLocalDate() to it.result }
        }
        val nights = nights(
            ifAllowed<SleepSessionRecord>(granted, nightRange).map { session ->
                Slept(
                    session.metadata.dataOrigin.packageName, session.startTime.toEpochMilli(), session.endTime.toEpochMilli(),
                    session.stages.map { Stage(it.startTime.toEpochMilli(), it.endTime.toEpochMilli(), phaseOf(it.stage)) },
                )
            },
            zone,
        )
        /** By day. What was measured in the evening of a night belongs to the next day, so both days are looked at. */
        fun calmest(measured: List<Pair<Long, Double>>): (LocalDate) -> Double? {
            val perDay = measured.groupBy { Instant.ofEpochMilli(it.first).atZone(zone).toLocalDate() }
            return { date ->
                val night = nights[date]
                val own = perDay[date].orEmpty()
                calm(if (night == null) own else own + perDay[date.minusDays(1)].orEmpty().filter { it.first >= night.from }, night)
            }
        }
        val variability = calmest(
            ifAllowed<HeartRateVariabilityRmssdRecord>(granted, nightRange).map { it.time.toEpochMilli() to it.heartRateVariabilityMillis },
        )
        val oxygen = calmest(ifAllowed<OxygenSaturationRecord>(granted, nightRange).map { it.time.toEpochMilli() to it.percentage.value })
        val breathing = calmest(ifAllowed<RespiratoryRateRecord>(granted, nightRange).map { it.time.toEpochMilli() to it.rate })
        val skin = calmest(
            if (!has(HealthConnectFeatures.FEATURE_SKIN_TEMPERATURE)) emptyList()
            else ifAllowed<SkinTemperatureRecord>(granted, nightRange).flatMap { record ->
                record.deltas.map { it.time.toEpochMilli() to it.delta.inCelsius }
            },
        )
        return generateSequence(first) { it.plusDays(1) }.takeWhile { it <= today }.toList().map { date ->
            val total = totals[date]
            val night = nights[date]
            val given = total?.get(RestingHeartRateRecord.BPM_AVG)?.toInt()
            val guess = if (given == null && night != null && may<HeartRateRecord>(granted)) restingFrom(beats(night), night) else null
            Day(
                date,
                steps = total?.get(StepsRecord.COUNT_TOTAL)?.toInt(),
                metres = total?.get(DistanceRecord.DISTANCE_TOTAL)?.inMeters?.roundToInt(),
                activeKcal = total?.get(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL)?.inKilocalories?.roundToInt(),
                night = night,
                resting = given ?: guess,
                restingIsGuess = guess != null,
                variability = variability(date),
                oxygen = oxygen(date),
                breathing = breathing(date),
                skin = skin(date),
                lowest = total?.get(HeartRateRecord.BPM_MIN)?.toInt(),
                highest = total?.get(HeartRateRecord.BPM_MAX)?.toInt(),
            )
        }
    }

    private suspend fun beats(night: Night): List<Pair<Long, Int>> {
        val range = TimeRangeFilter.between(Instant.ofEpochMilli(night.from), Instant.ofEpochMilli(night.to))
        return all(HeartRateRecord::class, range).flatMap { record ->
            record.samples.map { it.time.toEpochMilli() to it.beatsPerMinute.toInt() }
        }
    }

    /** Lowest and highest heart rate for each hour of [date]. */
    suspend fun hours(date: LocalDate): List<Hour> {
        if (!available) return emptyList()
        if (!may<HeartRateRecord>(granted())) return emptyList()
        val zone = zone()
        val range = TimeRangeFilter.between(date.atStartOfDay(zone).toInstant(), date.plusDays(1).atStartOfDay(zone).toInstant())
        val metrics = setOf(HeartRateRecord.BPM_MIN, HeartRateRecord.BPM_MAX)
        return client.aggregateGroupByDuration(AggregateGroupByDurationRequest(metrics, range, Duration.ofHours(1))).mapNotNull {
            val lowest = it.result[HeartRateRecord.BPM_MIN] ?: return@mapNotNull null
            Hour(it.startTime, lowest.toInt(), (it.result[HeartRateRecord.BPM_MAX] ?: lowest).toInt())
        }
    }

    /** Workouts since [first]. Heart rate and the like are only looked up for those that are not [known] or were changed. */
    suspend fun trainings(first: LocalDate, known: Map<String, Training>): List<Training> {
        val granted = granted()
        val metrics = buildSet {
            if (may<HeartRateRecord>(granted)) addAll(listOf(HeartRateRecord.BPM_AVG, HeartRateRecord.BPM_MAX))
            if (may<DistanceRecord>(granted)) add(DistanceRecord.DISTANCE_TOTAL)
            if (may<TotalCaloriesBurnedRecord>(granted)) add(TotalCaloriesBurnedRecord.ENERGY_TOTAL)
        }
        return ifAllowed<ExerciseSessionRecord>(granted, TimeRangeFilter.after(first.atStartOfDay(zone()).toInstant())).map { session ->
            val plain = Training(
                session.metadata.id, session.metadata.dataOrigin.packageName, session.exerciseType, session.title,
                session.startTime.toEpochMilli(), session.endTime.toEpochMilli(),
            )
            val before = known[plain.id]
            if (before != null && before.from == plain.from && before.to == plain.to && before.heart != null) return@map before
            if (metrics.isEmpty() || !session.endTime.isAfter(session.startTime)) return@map plain
            // Only from the app that recorded it: without that, a band would add its own steps and calories.
            val total = client.aggregate(
                AggregateRequest(
                    metrics, TimeRangeFilter.between(session.startTime, session.endTime), setOf(DataOrigin(plain.app)),
                ),
            )
            plain.copy(
                kcal = total[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.inKilocalories?.roundToInt(),
                metres = total[DistanceRecord.DISTANCE_TOTAL]?.inMeters?.roundToInt()?.takeIf { it > 0 },
                heart = total[HeartRateRecord.BPM_AVG]?.toInt(),
                highest = total[HeartRateRecord.BPM_MAX]?.toInt(),
            )
        }
    }

    /** Weighings that other apps recorded. */
    suspend fun weighings(first: LocalDate): List<Weighing> {
        val granted = granted()
        val range = TimeRangeFilter.after(first.atStartOfDay(zone()).toInstant())
        val fats = ifAllowed<BodyFatRecord>(granted, range)
        return ifAllowed<WeightRecord>(granted, range).filter { it.metadata.dataOrigin.packageName != context.packageName }.map { record ->
            val app = record.metadata.dataOrigin
            val fat = fats.filter { it.metadata.dataOrigin == app }
                .minByOrNull { Duration.between(it.time, record.time).abs() }
                ?.takeIf { Duration.between(it.time, record.time).abs() < Duration.ofMinutes(2) }
            Weighing(record.time.toEpochMilli(), record.weight.inKilograms, fat = fat?.percentage?.value, from = app.packageName)
        }
    }

    /** The last height, in centimetres. */
    suspend fun height(): Int? = ifAllowed<HeightRecord>(granted(), TimeRangeFilter.after(Instant.now() - Duration.ofDays(3650)))
        .maxByOrNull { it.time }?.let { (it.height.inMeters * 100).roundToInt() }

    /** Every record has a fixed name, so writing it again replaces it. */
    suspend fun write(weighing: Weighing, fat: Double?) {
        val at = Instant.ofEpochMilli(weighing.at)
        val zone = zone().rules.getOffset(at)
        val version = System.currentTimeMillis()
        fun about(part: String) = Metadata.activelyRecorded(Device(type = Device.TYPE_SCALE), name(weighing, part), version)
        client.insertRecords(
            listOfNotNull(
                WeightRecord(at, zone, Mass.kilograms(weighing.net), about("weight")),
                fat?.let { BodyFatRecord(at, zone, Percentage(it), about("fat")) },
            ),
        )
    }

    suspend fun delete(weighing: Weighing) {
        if (!canWrite()) return
        client.deleteRecords(WeightRecord::class, emptyList(), listOf(name(weighing, "weight")))
        client.deleteRecords(BodyFatRecord::class, emptyList(), listOf(name(weighing, "fat")))
    }

    suspend fun canWriteBand() = granted().containsAll(WRITING_BAND)

    /** Hands over [days] of the band. Every record has a fixed name, so doing it again replaces what was there. */
    suspend fun write(days: List<BandDay>) {
        val zone = zone()
        val now = Instant.now()
        val version = now.toEpochMilli()
        val device = Device(type = Device.TYPE_FITNESS_BAND)
        fun offset(at: Instant) = zone.rules.getOffset(at)
        val records = days.flatMap { day ->
            fun about(part: String) = Metadata.autoRecorded(device, "libratua-band-${day.date}-$part", version)
            fun at(minute: Int) = Instant.ofEpochMilli(moment(day.date, minute, zone))
            /** From its beginning to its end, or to now for the quarter that is still going on. */
            fun quarter(index: Int) = at(index * 15).let { it to minOf(it + Duration.ofMinutes(15), now) }
            buildList<Record> {
                day.steps.filterValues { it > 0 }.forEach { (index, count) ->
                    val (from, to) = quarter(index)
                    if (to > from) add(StepsRecord(from, offset(from), to, offset(to), count.toLong(), about("steps-$index")))
                }
                day.metres.filterValues { it > 0 }.forEach { (index, metres) ->
                    val (from, to) = quarter(index)
                    if (to > from) add(DistanceRecord(from, offset(from), to, offset(to), Length.meters(metres.toDouble()), about("metres-$index")))
                }
                day.beats.entries.groupBy { it.key / 60 }.forEach { (hour, some) ->
                    val samples = some.sortedBy { it.key }.map { HeartRateRecord.Sample(at(it.key), it.value.toLong()) }
                    val from = samples.first().time
                    val to = samples.last().time + Duration.ofSeconds(1)
                    add(HeartRateRecord(from, offset(from), to, offset(to), samples, about("beats-$hour")))
                }
                day.oxygen.forEach { (minute, value) ->
                    add(OxygenSaturationRecord(at(minute), offset(at(minute)), Percentage(value.toDouble()), about("oxygen-$minute")))
                }
                day.variability.forEach { (minute, value) ->
                    add(HeartRateVariabilityRmssdRecord(at(minute), offset(at(minute)), value.toDouble(), about("variability-$minute")))
                }
                day.sleeps.forEachIndexed { index, slept ->
                    val from = Instant.ofEpochMilli(slept.from)
                    val to = Instant.ofEpochMilli(slept.to)
                    val stages = slept.stages.map { SleepSessionRecord.Stage(Instant.ofEpochMilli(it.from), Instant.ofEpochMilli(it.to), stageOf(it.phase)) }
                    add(SleepSessionRecord(from, offset(from), to, offset(to), about("sleep-$index"), stages = stages))
                }
            }
        }
        records.chunked(500).forEach { client.insertRecords(it) }
    }

    private fun name(weighing: Weighing, part: String) = "libratua-${weighing.at}-$part"

    /** Which app delivered what over the last [LOOK_BACK] days. */
    suspend fun arrived(): List<Arrived> {
        val granted = granted()
        return kinds.map { kind ->
            if (kind.permission !in granted) return@map Arrived(kind.title, false, emptyList())
            // Each apart, so one that fails does not hide the rest.
            val sources = try {
                sourcesOf(origins(kind))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Libratua", "Health Connect", e)
                null
            }
            Arrived(kind.title, true, sources)
        }
    }

    private suspend fun <T : Record> origins(kind: Kind<T>) =
        all(kind.type, TimeRangeFilter.after(Instant.now() - Duration.ofDays(LOOK_BACK)))
            .map { it.metadata.dataOrigin.packageName to kind.end(it) }

    companion object {
        const val LOOK_BACK = 7L
        val WRITING = setOf(
            HealthPermission.getWritePermission(WeightRecord::class), HealthPermission.getWritePermission(BodyFatRecord::class),
        )

        val WRITING_BAND = listOf<KClass<out Record>>(
            StepsRecord::class, DistanceRecord::class, HeartRateRecord::class, OxygenSaturationRecord::class,
            HeartRateVariabilityRmssdRecord::class, SleepSessionRecord::class,
        ).mapTo(HashSet()) { HealthPermission.getWritePermission(it) }

        private fun stageOf(phase: Phase) = when (phase) {
            Phase.DEEP -> SleepSessionRecord.STAGE_TYPE_DEEP
            Phase.REM -> SleepSessionRecord.STAGE_TYPE_REM
            Phase.LIGHT -> SleepSessionRecord.STAGE_TYPE_LIGHT
            Phase.AWAKE -> SleepSessionRecord.STAGE_TYPE_AWAKE
            Phase.ASLEEP -> SleepSessionRecord.STAGE_TYPE_SLEEPING
        }

        private fun phaseOf(stage: Int) = when (stage) {
            SleepSessionRecord.STAGE_TYPE_DEEP -> Phase.DEEP
            SleepSessionRecord.STAGE_TYPE_REM -> Phase.REM
            SleepSessionRecord.STAGE_TYPE_LIGHT -> Phase.LIGHT
            SleepSessionRecord.STAGE_TYPE_AWAKE, SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED,
            SleepSessionRecord.STAGE_TYPE_OUT_OF_BED -> Phase.AWAKE
            else -> Phase.ASLEEP
        }
    }
}
