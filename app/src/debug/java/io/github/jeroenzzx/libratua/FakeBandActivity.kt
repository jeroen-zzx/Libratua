package io.github.jeroenzzx.libratua

import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.os.Bundle
import android.util.Log
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Plays an H59 on a second emulator, so that the whole conversation can be tested over Bluetooth. Nothing in it is real. */
@SuppressLint("MissingPermission")
class FakeBandActivity : Activity() {
    private lateinit var server: BluetoothGattServer
    private val short = characteristic(Band.NOTIFY, BluetoothGattCharacteristic.PROPERTY_NOTIFY)
    private val long = characteristic(Band.LONG_NOTIFY, BluetoothGattCharacteristic.PROPERTY_NOTIFY)
    private val waiting = LinkedBlockingQueue<Triple<BluetoothDevice, BluetoothGattCharacteristic, ByteArray>>()
    private val sent = Semaphore(0)
    private var heart = intArrayOf(1, 30)
    private var oxygen = 0

    private fun characteristic(id: UUID, properties: Int) = BluetoothGattCharacteristic(
        id, properties, BluetoothGattCharacteristic.PERMISSION_WRITE or BluetoothGattCharacteristic.PERMISSION_READ,
    ).apply {
        if (properties == BluetoothGattCharacteristic.PROPERTY_NOTIFY) {
            addDescriptor(BluetoothGattDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"), BluetoothGattDescriptor.PERMISSION_WRITE))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val manager = getSystemService(BluetoothManager::class.java)
        manager.adapter.name = "H59_FAKE"
        server = manager.openGattServer(this, callback)
        server.addService(service(Band.SERVICE, Band.WRITE, short))
        thread(isDaemon = true) {
            while (true) {
                val (to, from, value) = waiting.take()
                server.notifyCharacteristicChanged(to, from, false, value)
                sent.tryAcquire(2, TimeUnit.SECONDS)
            }
        }
    }

    private fun service(id: UUID, write: UUID, notify: BluetoothGattCharacteristic) = BluetoothGattService(id, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
        addCharacteristic(characteristic(write, BluetoothGattCharacteristic.PROPERTY_WRITE))
        addCharacteristic(notify)
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            if (service.uuid == Band.SERVICE) {
                server.addService(service(Band.LONG_SERVICE, Band.LONG_WRITE, long))
                return
            }
            getSystemService(BluetoothManager::class.java).adapter.bluetoothLeAdvertiser!!.startAdvertising(
                AdvertiseSettings.Builder().setConnectable(true).setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).build(),
                AdvertiseData.Builder().setIncludeDeviceName(true).build(),
                object : AdvertiseCallback() {
                    override fun onStartSuccess(settings: AdvertiseSettings) = log("advertising")
                    override fun onStartFailure(errorCode: Int) = log("failed $errorCode")
                },
            )
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) = sent.release()
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) = log("state $newState")

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, id: Int, descriptor: BluetoothGattDescriptor, prepared: Boolean, answer: Boolean, offset: Int, value: ByteArray,
        ) {
            if (answer) server.sendResponse(device, id, 0, offset, value)
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, id: Int, target: BluetoothGattCharacteristic, prepared: Boolean, answer: Boolean, offset: Int, value: ByteArray,
        ) {
            if (answer) server.sendResponse(device, id, 0, offset, value)
            log("heard ${value.toHexString()}")
            if (target.uuid == Band.LONG_WRITE) longAnswer(value[1].toInt()).toList().chunked(20).forEach { waiting.put(Triple(device, long, it.toByteArray())) }
            else answers(value.map { it.toInt() and 0xff }).forEach { waiting.put(Triple(device, short, it)) }
        }
    }

    private fun log(text: String) {
        Log.i("FakeBand", text)
    }

    private fun answers(asked: List<Int>): List<ByteArray> = when (asked[0]) {
        0x03 -> listOf(Band.packet(0x03, 77, 0))
        0x16 -> {
            if (asked[1] == 2) heart = intArrayOf(asked[2], asked[3])
            listOf(Band.packet(0x16, asked[1], heart[0], heart[1]))
        }
        0x2c -> {
            if (asked[1] == 2) oxygen = asked[2]
            listOf(Band.packet(0x2c, asked[1], oxygen))
        }
        0x36, 0x38 -> listOf(Band.packet(asked[0], asked[1], 1))
        0x43 -> {
            val date = LocalDate.now().minusDays(asked[1].toLong())
            fun coded(number: Int) = number / 10 * 16 + number % 10
            val day = intArrayOf(0x43, coded(date.year % 100), coded(date.monthValue), coded(date.dayOfMonth))
            // Nothing of three days ago, 100 steps in the first quarter and 1000 at eight.
            if (asked[1] == 3) listOf(Band.packet(0x43, 0xff))
            else listOf(Band.packet(0x43, 0xf0, 2), Band.packet(*day, 0, 0, 2, 5, 0, 100, 0, 70, 0), Band.packet(*day, 32, 1, 2, 50, 0, 0xe8, 3, 0xbc, 2))
        }
        0x15 -> listOf(Band.packet(0x15, 0, 24, 5)) + (1..23).map { number ->
            Band.packet(0x15, number, *IntArray(13) { if (number == 1 && it < 4) 0 else if (number < 8) 52 + it % 4 else 80 })
        }
        0x37 -> listOf(Band.packet(0x37, 0, 5, 30), Band.packet(0x37, 1, 0, 35, 45)) + (2..4).map { Band.packet(0x37, it, 40) }
        0x39 -> if (asked[1] > 5) emptyList() else listOf(Band.packet(0x39, 0, 5, 30), Band.packet(0x39, 1, 0, 48, 50)) + (2..4).map { Band.packet(0x39, it, 30) }
        0x1e -> if (asked[1] == 1) listOf(0, 71, 72, 73).map { Band.packet(0x1e, it) } else emptyList()
        else -> listOf(Band.packet(*asked.take(2).toIntArray()))
    }

    private fun longAnswer(type: Int): ByteArray {
        val contents = if (type == Band.SLEEP) {
            // Every night from 22:40 to 06:20, more than one piece can hold.
            val phases = (1..4).flatMap { listOf(2, 40, 3, 35, 4, 30, 5, 10) }
            listOf(7) + (6 downTo 0).flatMap { ago -> listOf(ago, 4 + phases.size, 1360 and 0xff, 1360 shr 8, 380 and 0xff, 380 shr 8) + phases }
        } else {
            (2 downTo 0).flatMap { ago -> listOf(ago) + (0..23).flatMap { listOf(95, 98) } }
        }
        return (listOf(0xbc, type, contents.size and 0xff, contents.size shr 8, 0, 0) + contents).map { it.toByte() }.toByteArray()
    }
}
