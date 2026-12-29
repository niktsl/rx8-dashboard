package com.rx8.dash.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import com.rx8.dash.core.ElmIo
import com.rx8.dash.core.ElmIoException
import com.rx8.dash.core.ElmTimeoutException
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** ELM327 byte stream over the BLE GATT UART service used by many unpaired OBDII adapters. */
class BleElmIo(
    context: Context,
    private val device: BluetoothDevice,
) : ElmIo {

    private sealed interface Event {
        data class Connected(val status: Int, val state: Int) : Event
        data class ServicesDiscovered(val status: Int) : Event
        data class DescriptorWritten(val status: Int) : Event
        data class CharacteristicWritten(val status: Int) : Event
        data class Notification(val value: ByteArray) : Event
    }

    private val appContext = context.applicationContext
    private val events = Channel<Event>(Channel.UNLIMITED)
    private val pending = ArrayDeque<Byte>()

    @Volatile
    private var gatt: BluetoothGatt? = null

    private var inputCharacteristic: BluetoothGattCharacteristic? = null
    private var outputCharacteristic: BluetoothGattCharacteristic? = null
    private var writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            events.trySend(Event.Connected(status, newState))
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            events.trySend(Event.ServicesDiscovered(status))
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            events.trySend(Event.DescriptorWritten(status))
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            events.trySend(Event.CharacteristicWritten(status))
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            characteristic.value?.let { events.trySend(Event.Notification(it.copyOf())) }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            events.trySend(Event.Notification(value.copyOf()))
        }
    }

    @SuppressLint("MissingPermission") // caller checks BLUETOOTH_CONNECT before opening the adapter
    suspend fun connect() {
        withContext(Dispatchers.IO) {
            try {
                withTimeout(CONNECT_TIMEOUT_MS) {
                    val opened = device.connectGatt(appContext, false, callback, BluetoothDevice.TRANSPORT_LE)
                        ?: throw ElmIoException("Could not start BLE connection")
                    gatt = opened
                    val connected = awaitEvent<Event.Connected>()
                    if (connected.status != BluetoothGatt.GATT_SUCCESS ||
                        connected.state != BluetoothProfile.STATE_CONNECTED
                    ) {
                        throw ElmIoException("BLE connection failed (status ${connected.status})")
                    }
                    if (!opened.discoverServices()) throw ElmIoException("Could not discover BLE adapter services")
                    val services = awaitEvent<Event.ServicesDiscovered>()
                    if (services.status != BluetoothGatt.GATT_SUCCESS) {
                        throw ElmIoException("BLE service discovery failed (status ${services.status})")
                    }
                    configureCharacteristics(opened)
                }
            } catch (e: TimeoutCancellationException) {
                close()
                throw ElmIoException("BLE connection timed out", e)
            } catch (e: CancellationException) {
                close()
                throw e
            } catch (e: ElmIoException) {
                close()
                throw e
            } catch (e: Exception) {
                close()
                throw ElmIoException("Could not connect to BLE adapter: ${e.message}", e)
            }
        }
    }

    private suspend fun configureCharacteristics(connection: BluetoothGatt) {
        val pair = connection.services.firstNotNullOfOrNull { service ->
            val characteristics = service.characteristics
            val input = characteristics.firstOrNull {
                it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                    BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
            }
            val output = characteristics.firstOrNull {
                it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or
                    BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
            }
            if (input != null && output != null) input to output else null
        }
            ?: throw ElmIoException("BLE adapter has no UART service with readable and writable characteristics")
        val (input, output) = pair
        val cccd = input.getDescriptor(CCCD_UUID)
            ?: throw ElmIoException("BLE notification characteristic has no CCCD descriptor")
        inputCharacteristic = input
        outputCharacteristic = output
        writeType = if (output.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        if (!connection.setCharacteristicNotification(input, true)) {
            throw ElmIoException("Could not enable BLE adapter notifications")
        }
        cccd.value = if (input.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        }
        if (!connection.writeDescriptor(cccd)) throw ElmIoException("Could not subscribe to BLE adapter notifications")
        val result = awaitEvent<Event.DescriptorWritten>()
        if (result.status != BluetoothGatt.GATT_SUCCESS) {
            throw ElmIoException("BLE notification subscription failed (status ${result.status})")
        }
    }

    override suspend fun write(command: String) {
        val connection = gatt ?: throw ElmIoException("Not connected")
        val characteristic = outputCharacteristic ?: throw ElmIoException("Not connected")
        drainNotifications()
        val bytes = (command + "\r").toByteArray(Charsets.US_ASCII)
        withContext(Dispatchers.IO) {
            for (chunk in bytes.asList().chunked(MAX_WRITE_BYTES)) {
                characteristic.writeType = writeType
                characteristic.value = chunk.toByteArray()
                if (!connection.writeCharacteristic(characteristic)) {
                    throw ElmIoException("BLE write was rejected")
                }
                if (writeType == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) {
                    val result = awaitEvent<Event.CharacteristicWritten>()
                    if (result.status != BluetoothGatt.GATT_SUCCESS) {
                        throw ElmIoException("BLE write failed (status ${result.status})")
                    }
                }
            }
        }
    }

    override suspend fun readUntilPrompt(timeoutMs: Long): String {
        if (gatt == null || inputCharacteristic == null) throw ElmIoException("Not connected")
        val result = StringBuilder()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        withContext(Dispatchers.IO) {
            while (true) {
                while (pending.isNotEmpty()) {
                    val c = pending.removeFirst().toInt().toChar()
                    if (c == PROMPT) return@withContext result.toString()
                    if (c != '\u0000') result.append(c)
                    if (result.length > MAX_RESPONSE_CHARS) {
                        throw ElmIoException("Response too long without prompt")
                    }
                }
                val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                if (remainingMs <= 0L) throw ElmTimeoutException("No '>' prompt within $timeoutMs ms")
                val notification = withTimeoutOrNull(remainingMs) {
                    awaitEvent<Event.Notification>()
                } ?: throw ElmTimeoutException("No '>' prompt within $timeoutMs ms")
                notification.value.forEach { pending.addLast(it) }
            }
        }
        return result.toString()
    }

    override fun close() {
        inputCharacteristic = null
        outputCharacteristic = null
        val connection = gatt
        gatt = null
        if (connection != null) {
            try {
                connection.disconnect()
            } catch (_: SecurityException) {
                // The socket is still closed below if permission was revoked mid-session.
            }
            connection.close()
        }
        events.close()
    }

    private suspend inline fun <reified T : Event> awaitEvent(): T {
        while (true) {
            val event = events.receive()
            if (event is T) return event
            if (event is Event.Connected && event.state == BluetoothProfile.STATE_DISCONNECTED) {
                throw ElmIoException("BLE adapter disconnected (status ${event.status})")
            }
        }
    }

    private fun drainNotifications() {
        pending.clear()
        while (events.tryReceive().isSuccess) Unit
    }

    companion object {
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val CONNECT_TIMEOUT_MS = 20_000L
        private const val MAX_WRITE_BYTES = 20
        private const val MAX_RESPONSE_CHARS = 16 * 1024
        private const val PROMPT = '>'
    }
}
