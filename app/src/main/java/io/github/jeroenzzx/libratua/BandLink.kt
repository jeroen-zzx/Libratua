package io.github.jeroenzzx.libratua

import android.Manifest
import android.annotation.SuppressLint
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.UUID

private val SWITCH: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

/** Why the band could not be read. */
enum class BandTrouble(val text: Int) {
    NOT_ALLOWED(R.string.band_not_allowed), OFF(R.string.bluetooth_off_band), HELD(R.string.band_held), AWAY(R.string.band_away),
    SILENT(R.string.band_silent)
}

private class BandFailure(val trouble: BandTrouble, why: String) : IOException(why)

private val Context.bluetooth get() = getSystemService(BluetoothManager::class.java)

/** Bands nearby, for as long as it is collected. A band that is connected to something does not announce itself. */
@SuppressLint("MissingPermission")
fun bandsNearby(context: Context, address: String? = null): Flow<BluetoothDevice> = callbackFlow {
    val adapter = context.bluetooth.adapter
    val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
    val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val name = result.scanRecord?.deviceName ?: result.device.name.orEmpty()
            if (address != null || Band.NAME.matches(name)) trySend(result.device)
        }

        override fun onScanFailed(errorCode: Int) {
            close(IOException("Bluetooth $errorCode"))
        }
    }
    val filters = address?.let { listOf(ScanFilter.Builder().setDeviceAddress(it).build()) }
    scanner?.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
    awaitClose { if (adapter?.isEnabled == true) scanner?.stopScan(callback) }
}

/** One conversation with the band: one thing is asked at a time. */
@SuppressLint("MissingPermission")
class Talk(private val log: (String) -> Unit) : BluetoothGattCallback() {
    val connected = CompletableDeferred<Boolean>()
    @Volatile private var pending: CompletableDeferred<Int>? = null
    private val short = Channel<ByteArray>(Channel.UNLIMITED)
    private val long = Channel<ByteArray>(Channel.UNLIMITED)
    lateinit var gatt: BluetoothGatt

    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
        log("state $newState, status $status")
        val there = newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS
        connected.complete(there)
        if (!there) {
            val gone = IOException("Disconnected, status $status")
            short.close(gone)
            long.close(gone)
            pending?.completeExceptionally(gone)
        }
    }

    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) = answered(status)
    override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) = answered(status)
    override fun onCharacteristicWrite(gatt: BluetoothGatt, target: BluetoothGattCharacteristic, status: Int) = answered(status)

    private fun answered(status: Int) {
        pending?.complete(status)
    }

    override fun onCharacteristicChanged(gatt: BluetoothGatt, source: BluetoothGattCharacteristic, value: ByteArray) {
        log("< ${value.toHexString()}")
        if (value.isEmpty()) return
        if (source.uuid == Band.NOTIFY) short.trySend(value) else long.trySend(value)
    }

    private suspend fun request(start: () -> Boolean) {
        val answer = CompletableDeferred<Int>()
        pending = answer
        if (!start()) throw IOException("Refused")
        val status = withTimeoutOrNull(8_000) { answer.await() } ?: throw IOException("No answer")
        if (status != BluetoothGatt.GATT_SUCCESS) throw IOException("Status $status")
    }

    suspend fun begin() {
        request { gatt.discoverServices() }
        listOf(Band.SERVICE to Band.NOTIFY, Band.LONG_SERVICE to Band.LONG_NOTIFY).forEach { (service, notify) ->
            val source = gatt.getService(service)?.getCharacteristic(notify) ?: throw BandFailure(BandTrouble.SILENT, "No $service")
            val switch = source.getDescriptor(SWITCH) ?: throw BandFailure(BandTrouble.SILENT, "No switch in $service")
            gatt.setCharacteristicNotification(source, true)
            request { gatt.writeDescriptor(switch, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS }
        }
        // It needs a moment before it listens.
        delay(2_000)
    }

    /** What came too late for an earlier question. */
    private fun forget(channel: Channel<ByteArray>) {
        do { val late = channel.tryReceive() } while (late.isSuccess)
    }

    private suspend fun write(service: UUID, characteristic: UUID, packet: ByteArray) {
        log("> ${packet.toHexString()}")
        val target = gatt.getService(service)?.getCharacteristic(characteristic) ?: throw BandFailure(BandTrouble.SILENT, "No $service")
        request { gatt.writeCharacteristic(target, packet, target.writeType) == BluetoothStatusCodes.SUCCESS }
    }

    suspend fun tell(packet: ByteArray) = write(Band.SERVICE, Band.WRITE, packet)

    /** The packets of the answer up to the last one, or null when it stays silent. */
    suspend fun ask(packet: ByteArray, done: (List<ByteArray>) -> Boolean = { true }): List<ByteArray>? {
        forget(short)
        tell(packet)
        val answer = mutableListOf<ByteArray>()
        return withTimeoutOrNull(12_000) {
            do {
                val value = short.receive()
                if (value.size == 16 && value[0] == packet[0]) answer += value
            } while (answer.isEmpty() || !done(answer))
            answer
        }
    }

    /** One long answer, put together from its pieces. */
    suspend fun askLong(type: Int): ByteArray? {
        forget(long)
        write(Band.LONG_SERVICE, Band.LONG_WRITE, Band.long(type))
        return withTimeoutOrNull(20_000) {
            var answer = ByteArray(0)
            while (true) {
                answer += long.receive()
                val size = Band.size(answer)
                if (size == null) answer = ByteArray(0)
                else if (answer.size >= size) {
                    if (Band.type(answer) == type) break
                    answer = ByteArray(0)
                }
            }
            answer.copyOf(Band.size(answer)!!)
        }
    }

    /** Every heart rate it sends during [millis]. */
    suspend fun live(millis: Long, heard: (Int) -> Unit) {
        forget(short)
        tell(Band.LIVE)
        withTimeoutOrNull(millis) { while (true) Band.live(short.receive())?.let(heard) }
        tell(Band.STOP_LIVE)
    }
}

/** The band that was chosen. */
data class Chosen(val name: String, val address: String)

/** [battery] is a percentage. */
data class BandState(
    val busy: Boolean = false, val at: Long? = null, val battery: Int? = null, val charging: Boolean = false,
    val habits: Habits? = null, val trouble: BandTrouble? = null,
)

/** Fetches from the band, and keeps what it told in detail for [KEEP] days. The days themselves stay forever. */
class BandKeeper(private val app: LibratuaApp) {
    val days = Kept(File(app.filesDir, "band.json"), BandDay::toJson, BandDay::from) { it.date }

    private val state = MutableStateFlow(BandState(at = app.settings.bandAt, habits = app.settings.habits))
    val now: StateFlow<BandState> = state

    private val beatState = MutableStateFlow<Int?>(null)

    /** The heart rate that is being measured right now. */
    val beat: StateFlow<Int?> = beatState

    private val lines = ArrayDeque<String>()

    /** What was said back and forth, to find out what is wrong. It holds what was measured, so it only leaves by hand. */
    val log get() = synchronized(lines) { lines.joinToString("\n") }

    private fun note(line: String) = synchronized(lines) {
        lines += "${LocalTime.now().truncatedTo(ChronoUnit.MILLIS)} $line"
        if (lines.size > 1_500) lines.removeFirst()
        Unit
    }

    private val oneAtATime = Mutex()

    @SuppressLint("MissingPermission")
    private fun held(address: String) = app.bluetooth.getConnectedDevices(BluetoothProfile.GATT).any { it.address == address }

    /**
     * Connects, lets [work] talk and disconnects. Never while another app is connected: the band answers everyone at once, so
     * Gadgetbridge would take these answers for its own and store them on the wrong day.
     */
    @SuppressLint("MissingPermission")
    private suspend fun <T> connected(work: suspend Talk.() -> T): T {
        val chosen = app.settings.band.value ?: throw BandFailure(BandTrouble.AWAY, "No band")
        if (app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            throw BandFailure(BandTrouble.NOT_ALLOWED, "Not allowed")
        }
        val adapter = app.bluetooth.adapter?.takeIf { it.isEnabled } ?: throw BandFailure(BandTrouble.OFF, "Bluetooth is off")
        // Shortly after the last time it may still be this app itself.
        repeat(4) { if (held(chosen.address)) delay(1_000) }
        if (held(chosen.address)) throw BandFailure(BandTrouble.HELD, "Another app is connected")

        var device = adapter.getRemoteDevice(chosen.address)
        repeat(2) { attempt ->
            val talk = Talk(::note)
            talk.gatt = device.connectGatt(
                app, false, talk, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, Handler(Looper.getMainLooper()),
            ) ?: throw IOException("No connection")
            try {
                if (withTimeoutOrNull(15_000) { talk.connected.await() } == true) {
                    talk.begin()
                    return talk.work()
                }
            } finally {
                withContext(NonCancellable) {
                    talk.gatt.disconnect()
                    delay(300)
                    talk.gatt.close()
                }
            }
            // Android can forget how to reach it, until it was seen again.
            if (attempt == 0) device = withTimeoutOrNull(12_000) { bandsNearby(app, chosen.address).firstOrNull() }
                ?: throw BandFailure(BandTrouble.AWAY, "Not seen")
        }
        throw BandFailure(BandTrouble.AWAY, "No connection")
    }

    /** Null when it went well. */
    private suspend fun attempt(work: suspend () -> Unit): BandTrouble? = oneAtATime.withLock {
        state.value = state.value.copy(busy = true)
        val trouble = try {
            withContext(Dispatchers.Default) { work() }
            null
        } catch (e: CancellationException) {
            state.value = state.value.copy(busy = false)
            throw e
        } catch (e: BandFailure) {
            note(e.message.orEmpty())
            e.trouble
        } catch (e: IOException) {
            note(e.toString())
            BandTrouble.AWAY
        } catch (e: SecurityException) {
            note(e.toString())
            BandTrouble.NOT_ALLOWED
        }
        state.value = state.value.copy(busy = false, trouble = trouble)
        trouble
    }

    /** Fetches what is new since the last time, or all that the band still knows. */
    suspend fun fetch(everything: Boolean = false) {
        if (app.settings.band.value == null) return
        val found = HashMap<LocalDate, BandDay>()
        fun add(day: BandDay) {
            found[day.date] = day.over(found[day.date])
        }
        val trouble = attempt {
            try {
                connected {
                    greet()
                    val last = app.settings.bandAt?.let { Instant.ofEpochMilli(it).atZone(zone()).toLocalDate() }
                    val back = if (everything || last == null) Band.DAYS
                    else (ChronoUnit.DAYS.between(last, LocalDate.now()).toInt() + 1).coerceIn(0, Band.DAYS)
                    if (!history(back, ::add)) throw BandFailure(BandTrouble.SILENT, "No history")
                }
            } finally {
                // Also when it walked away halfway.
                store(found)
            }
        }
        if (trouble == null) {
            val now = System.currentTimeMillis()
            app.settings.bandAt = now
            state.value = state.value.copy(at = now)
        }
        app.bandChanged(found.keys)
    }

    private fun store(found: Map<LocalDate, BandDay>) {
        val now = LocalDateTime.now()
        val known = days.all.value.associateBy { it.date }
        val good = found.values.filter { it.date <= now.toLocalDate() }
            .map { if (it.date == now.toLocalDate()) it.before(now.hour * 60 + now.minute) else it }
        val old = known.keys.filterTo(HashSet()) { it < now.toLocalDate().minusDays(KEEP) }
        days.save(good.map { it.over(known[it.date]) }, old)
    }

    private suspend fun Talk.greet() {
        tell(Band.HELLO)
        tell(Band.clock(LocalDateTime.now()))
        val profile = app.settings.profile.value
        val kg = trend(app.weighings.all.value).lastOrNull()?.kg
        if (profile.heightCm != null && profile.birthYear != null && kg != null) {
            tell(Band.wearer(profile.sex, LocalDate.now().year - profile.birthYear, profile.heightCm, kg.toInt()))
        }
        ask(Band.BATTERY)?.firstNotNullOfOrNull(Band::battery)?.let { (left, charging) ->
            state.value = state.value.copy(battery = left, charging = charging)
        }
        learnHabits()
    }

    private suspend fun Talk.learnHabits() {
        val habits = Band.habits(Band.ASK_HABITS.flatMap { ask(it, Band::habitDone).orEmpty() }) ?: return
        app.settings.habits = habits
        state.value = state.value.copy(habits = habits)
    }

    /** Whether it answered anything. A kind that it does not know stays silent, and then the rest still counts. */
    private suspend fun Talk.history(back: Int, add: (BandDay) -> Unit): Boolean {
        var answered = false
        /** From today to [last] days ago, until it stays silent. */
        suspend fun eachDay(last: Int, read: suspend (LocalDate, Int) -> Boolean) {
            for (ago in 0..last) if (read(LocalDate.now().minusDays(ago.toLong()), ago)) answered = true else return
        }
        askLong(Band.SLEEP)?.let { answer ->
            answered = true
            Band.sleep(answer, LocalDate.now(), zone()).forEach(add)
        }
        eachDay(back) { _, ago ->
            ask(Band.activity(ago), Band::activityDone)?.let { Band.activity(it).forEach(add) } != null
        }
        eachDay(back) { date, ago ->
            val from = if (ago == 0) LocalDateTime.now() else date.atStartOfDay()
            ask(Band.beats(from), Band::beatsDone)?.let { add(BandDay(date, beats = Band.beats(it))) } != null
        }
        ask(Band.STRESS, Band::halfHoursDone)?.let { add(BandDay(LocalDate.now(), stress = Band.halfHours(it))) }
        askLong(Band.OXYGEN)?.let { answer -> Band.oxygen(answer, LocalDate.now()).forEach(add) }
        eachDay(back.coerceAtMost(Band.DAYS - 1)) { date, ago ->
            ask(Band.variability(ago), Band::halfHoursDone)?.let { add(BandDay(date, variability = Band.halfHours(it))) } != null
        }
        return answered
    }

    suspend fun set(habits: Habits) = attempt {
        connected {
            Band.set(habits).forEach { tell(it) }
            learnHabits()
        }
    }

    suspend fun find() = attempt { connected { tell(Band.FIND) } }

    suspend fun measure() {
        attempt { connected { live(40_000) { beatState.value = it } } }
    }

    fun clearBeat() {
        beatState.value = null
    }

    fun choose(band: Chosen?) {
        app.settings.choose(band)
        app.settings.bandAt = null
        app.settings.habits = null
        state.value = BandState()
        BandJob.plan(app)
    }

    companion object {
        const val KEEP = 60L
    }
}

/** Fetches now and then while the app is closed, since the band only remembers the stress of today. */
class BandJob : JobService() {
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        // Android also runs it right after it was planned, and then there is nothing new.
        if (System.currentTimeMillis() - (app.settings.bandAt ?: 0) < EVERY / 4 || app.band.now.value.busy) return false
        job = app.scope.launch {
            app.band.fetch()
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        return false
    }

    companion object {
        private const val ID = 1
        private const val EVERY = 2 * 60 * 60_000L

        /** Starts or stops it, whichever the settings say. */
        fun plan(app: LibratuaApp) {
            val jobs = app.getSystemService(JobScheduler::class.java)
            val wanted = app.settings.band.value != null && app.settings.background.value
            if (!wanted) jobs.cancel(ID)
            else if (jobs.getPendingJob(ID) == null) {
                jobs.schedule(JobInfo.Builder(ID, ComponentName(app, BandJob::class.java)).setPeriodic(EVERY).setPersisted(true).build())
            }
        }
    }
}
