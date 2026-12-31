package io.github.jeroenzzx.libratua

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import java.io.IOException
import java.util.UUID

/** What the scale says at one moment. [ohm] is the resistance of the body, which it measures through bare feet. */
data class Frame(val kg: Double, val ohm: Int?, val steady: Boolean, val gone: Boolean)

/**
 * Reads what a Mi Body Composition Scale 2 announces to anyone nearby: two bytes of flags, seven of its clock, the
 * resistance and the weight. The clock is left alone, since it can be hours off.
 */
fun frameOf(data: ByteArray): Frame? {
    if (data.size != 13) return null
    fun word(at: Int) = (data[at].toInt() and 0xFF) or ((data[at + 1].toInt() and 0xFF) shl 8)
    val first = data[0].toInt()
    val second = data[1].toInt()
    // In kilos it counts by five grams, in jin (half a kilo) and pounds by hundredths.
    val kg = if (first and 0x01 != 0) word(11) / 100.0 * 0.45359237 else word(11) / 200.0
    return Frame(
        kg = kg,
        // While it is still measuring it fills in 65534.
        ohm = word(9).takeIf { second and 0x02 != 0 && it in 100..3000 },
        steady = second and 0x20 != 0,
        gone = second and 0x80 != 0,
    )
}

sealed interface Step {
    /** Nobody stands on it. */
    data object Empty : Step
    data class Settling(val kg: Double) : Step
    /** The weight is known, and the resistance is being measured. */
    data class Measuring(val kg: Double) : Step
    data class Done(val kg: Double, val ohm: Int?) : Step
}

/** Makes one weighing out of the many frames that the scale sends, some of them again and again. */
class Weigher {
    private val state = MutableStateFlow<Step>(Step.Empty)
    val step: StateFlow<Step> = state

    /** This weighing is over, but whoever it was still stands there. */
    private var over = false

    fun take(frame: Frame) {
        val before = state.value
        if (frame.gone) {
            over = false
            // Long after someone left, it still repeats the last weight. Only what was seen to begin counts.
            when (before) {
                is Step.Measuring -> state.value = Step.Done(frame.kg, frame.ohm)
                is Step.Settling -> state.value = Step.Empty
                else -> {}
            }
            return
        }
        if (over) return
        state.value = when {
            !frame.steady -> Step.Settling(frame.kg)
            frame.ohm == null -> Step.Measuring(frame.kg)
            else -> Step.Done(frame.kg, frame.ohm).also { over = true }
        }
    }

    /** The result was kept or thrown away. */
    fun clear() {
        state.value = Step.Empty
    }
}

private val SERVICE = ParcelUuid(UUID.fromString("0000181b-0000-1000-8000-00805f9b34fb"))

/** Listens to the scale for as long as it is collected. It never connects and sends nothing. */
@SuppressLint("MissingPermission")
fun listen(context: Context): Flow<Frame> = callbackFlow {
    val adapter = context.getSystemService(BluetoothManager::class.java).adapter
    val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
    val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            result.scanRecord?.getServiceData(SERVICE)?.let(::frameOf)?.let { trySend(it) }
        }

        override fun onScanFailed(errorCode: Int) {
            close(IOException("Bluetooth $errorCode"))
        }
    }
    scanner?.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
    awaitClose { if (adapter?.isEnabled == true) scanner?.stopScan(callback) }
}
