package com.havi.musiclink.core.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.protocol.DeviceInfoCodec
import com.havi.musiclink.core.protocol.Protocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Outcome of the connection sequence (PROTOCOL.md §1, steps 1–6). */
internal data class LinkSetup(val info: DeviceInfo, val mtu: Int)

/** What the link engine needs from a connected MusicLink device. */
internal interface LinkTransport {
    /** Negotiated ATT MTU. */
    val mtu: Int

    /** "1M", "2M" or "Coded". */
    val phy: StateFlow<String>

    /** Raw TX notification packets, in order. Closed when the link goes down. */
    val incoming: ReceiveChannel<ByteArray>

    /** Writes one packet to RX (write without response), suspending until the stack accepted it. */
    suspend fun writePacket(packet: ByteArray)

    suspend fun readRssi(): Int?

    /** Connection priority HIGH while bulk data (artwork) flows, BALANCED otherwise. */
    fun setHighThroughput(enabled: Boolean)

    /** Suspends until the link is down; returns a human-readable reason. */
    suspend fun awaitDisconnect(): String
}

/**
 * One GATT connection to a MusicLink device. All GATT operations go through a
 * [GattOperationQueue]; callbacks arrive on binder threads and only complete deferreds,
 * feed channels or update thread-safe state.
 *
 * Single use: after [close] (or a disconnect) create a new instance.
 */
@SuppressLint("MissingPermission") // connect() checks BLUETOOTH_CONNECT; everything else runs after it.
internal class GattClient(
    private val context: Context,
    private val device: BluetoothDevice,
    private val bluetooth: BluetoothEnvironment,
    private val log: CoreLog,
) : LinkTransport {

    private sealed interface GattEvent {
        data class MtuChanged(val mtu: Int, val status: Int) : GattEvent
        data class PhyChanged(val txPhy: Int, val status: Int) : GattEvent
        data class ServicesDiscovered(val status: Int) : GattEvent
        class CharacteristicRead(val uuid: UUID, val value: ByteArray, val status: Int) : GattEvent
        data class CharacteristicWritten(val uuid: UUID, val status: Int) : GattEvent
        data class DescriptorWritten(val uuid: UUID, val status: Int) : GattEvent
        data class RssiRead(val rssi: Int, val status: Int) : GattEvent
    }

    private val queue = GattOperationQueue<GattEvent>()
    private val connected = CompletableDeferred<Unit>()
    private val disconnected = CompletableDeferred<String>()
    private val closed = AtomicBoolean(false)

    private val incomingPackets = Channel<ByteArray>(Channel.UNLIMITED)
    override val incoming: ReceiveChannel<ByteArray> get() = incomingPackets

    private val _phy = MutableStateFlow("1M")
    override val phy: StateFlow<String> = _phy.asStateFlow()

    @Volatile
    override var mtu: Int = Protocol.MIN_MTU
        private set

    @Volatile
    private var gatt: BluetoothGatt? = null
    private var rx: BluetoothGattCharacteristic? = null
    private var highThroughput = false

    private val callback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                connected.complete(Unit)
                return
            }
            val what = if (newState == BluetoothProfile.STATE_CONNECTED) "Connection error" else "Disconnected"
            linkLost("$what (${GattStatus.describe(status)})", status)
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            // Also delivered unrequested when the peripheral starts the MTU exchange.
            if (status == BluetoothGatt.GATT_SUCCESS) this@GattClient.mtu = mtu
            queue.onEvent(GattEvent.MtuChanged(mtu, status))
        }

        override fun onPhyUpdate(gatt: BluetoothGatt, txPhy: Int, rxPhy: Int, status: Int) {
            onPhy(txPhy, status)
        }

        override fun onPhyRead(gatt: BluetoothGatt, txPhy: Int, rxPhy: Int, status: Int) {
            onPhy(txPhy, status)
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            queue.onEvent(GattEvent.ServicesDiscovered(status))
        }

        // API 33+: the value is passed in.
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            queue.onEvent(GattEvent.CharacteristicRead(characteristic.uuid, value.copyOf(), status))
        }

        // Below API 33 only. On 33+ the overload above handles reads; returning early guarantees we
        // never handle one read twice, whatever the framework's dispatch between the two overloads.
        @Deprecated("Replaced by the overload with a value parameter on API 33+")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            @Suppress("DEPRECATION")
            val value = characteristic.value?.copyOf() ?: ByteArray(0)
            queue.onEvent(GattEvent.CharacteristicRead(characteristic.uuid, value, status))
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            queue.onEvent(GattEvent.CharacteristicWritten(characteristic.uuid, status))
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            queue.onEvent(GattEvent.DescriptorWritten(descriptor.uuid, status))
        }

        // API 33+: the value is passed in.
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (characteristic.uuid == Protocol.TX_UUID) incomingPackets.trySend(value.copyOf())
        }

        // Below API 33 only (see onCharacteristicRead).
        @Deprecated("Replaced by the overload with a value parameter on API 33+")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            if (characteristic.uuid != Protocol.TX_UUID) return
            // Copy immediately: the stack reuses the characteristic object for the next notification.
            @Suppress("DEPRECATION")
            val value = characteristic.value ?: return
            incomingPackets.trySend(value.copyOf())
        }

        override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {
            queue.onEvent(GattEvent.RssiRead(rssi, status))
        }
    }

    /**
     * Runs the connection sequence: connect over LE, MTU 517 (2 s, best effort), 2M PHY (best
     * effort), service discovery, INFO read + version check, TX notifications. HELLO and the full
     * sync are the link engine's job.
     *
     * @param timeoutMs how long to wait for the link itself; null waits indefinitely (auto-connect).
     * @throws PermanentLinkException wrong device / incompatible firmware / no permission.
     * @throws GattException anything worth retrying.
     */
    suspend fun connect(autoConnect: Boolean, timeoutMs: Long?): LinkSetup {
        if (!bluetooth.hasConnectPermission()) throw PermanentLinkException("Bluetooth permission not granted")
        val g = guard("connectGatt") {
            device.connectGatt(context, autoConnect, callback, BluetoothDevice.TRANSPORT_LE)
        } ?: throw GattException("Bluetooth is not available")
        gatt = g
        if (closed.get()) {
            closeGatt(g)
            throw GattException("Connection cancelled")
        }

        if (timeoutMs == null) {
            connected.await()
        } else {
            withTimeoutOrNull(timeoutMs) { connected.await() }
                ?: throw GattException("No response from device (timed out after ${timeoutMs / 1000} s)")
        }
        log.i(TAG, "Link up, negotiating")

        requestMtu(g)
        requestPhy2M(g)

        val discovered = queue.run("Service discovery", DISCOVERY_TIMEOUT_MS, { it is GattEvent.ServicesDiscovered }) {
            startIf(guard("discoverServices") { g.discoverServices() } == true, "discoverServices returned false")
        } as GattEvent.ServicesDiscovered
        if (discovered.status != BluetoothGatt.GATT_SUCCESS) {
            val status = discovered.status
            throw GattException("Service discovery failed (${GattStatus.describe(status)})", status)
        }
        val service = g.getService(Protocol.SERVICE_UUID) ?: throw PermanentLinkException("Not a MusicLink device")
        val rxChar = service.getCharacteristic(Protocol.RX_UUID)
        val txChar = service.getCharacteristic(Protocol.TX_UUID)
        val infoChar = service.getCharacteristic(Protocol.INFO_UUID)
        if (rxChar == null || txChar == null || infoChar == null) {
            throw PermanentLinkException("Not a MusicLink device (characteristics missing)")
        }

        val info = readInfo(g, infoChar)
        log.i(
            TAG,
            "Device: ${info.firmwareName.ifEmpty { "unnamed firmware" }}, protocol v${info.protocolVersion}, " +
                "art ${info.artFormat} ${info.artWidth}×${info.artHeight} ≤ ${info.maxArtBytes} B",
        )
        if (info.protocolVersion != Protocol.VERSION) {
            throw PermanentLinkException(
                "Incompatible firmware (protocol v${info.protocolVersion}, app needs v${Protocol.VERSION})",
            )
        }

        enableNotifications(g, txChar)
        rx = rxChar
        return LinkSetup(info, mtu)
    }

    override suspend fun writePacket(packet: ByteArray) {
        val g = gatt ?: throw GattException("Not connected")
        val characteristic = rx ?: throw GattException("Link not ready")
        var failures = 0
        while (true) {
            // Write without response, but still one at a time: onCharacteristicWrite tells us the
            // packet left the stack's buffer, which is Android's only flow control for these writes.
            val written = queue.run(
                "Write",
                WRITE_TIMEOUT_MS,
                { it is GattEvent.CharacteristicWritten && it.uuid == Protocol.RX_UUID },
                busyRetries = 200,
                busyDelayMs = 5,
            ) { startWrite(g, characteristic, packet) } as GattEvent.CharacteristicWritten
            if (written.status == BluetoothGatt.GATT_SUCCESS) return
            if (++failures >= MAX_WRITE_FAILURES) {
                throw GattException("Write failed (${GattStatus.describe(written.status)})", written.status)
            }
            delay(20)
        }
    }

    override suspend fun readRssi(): Int? {
        val g = gatt ?: return null
        return try {
            val event = queue.run("RSSI", RSSI_TIMEOUT_MS, { it is GattEvent.RssiRead }) {
                if (guard("readRemoteRssi") { g.readRemoteRssi() } == true) StartResult.Started else StartResult.Busy
            } as GattEvent.RssiRead
            if (event.status == BluetoothGatt.GATT_SUCCESS) event.rssi else null
        } catch (e: GattException) {
            null
        }
    }

    override fun setHighThroughput(enabled: Boolean) {
        if (enabled == highThroughput) return
        highThroughput = enabled
        val g = gatt ?: return
        val priority = if (enabled) {
            BluetoothGatt.CONNECTION_PRIORITY_HIGH
        } else {
            BluetoothGatt.CONNECTION_PRIORITY_BALANCED
        }
        if (guard("requestConnectionPriority") { g.requestConnectionPriority(priority) } != true) {
            log.d(TAG, "Connection priority request not accepted")
        }
    }

    override suspend fun awaitDisconnect(): String = disconnected.await()

    /** Disconnects and releases the GATT client. Idempotent; always call when done. */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        linkLost("Link closed", status = null)
        val g = gatt ?: return
        gatt = null
        closeGatt(g)
    }

    // ---------------------------------------------------------------------------------------------

    private suspend fun requestMtu(g: BluetoothGatt) {
        try {
            val event = queue.run("MTU request", Protocol.MTU_REQUEST_TIMEOUT_MS, { it is GattEvent.MtuChanged }) {
                val requested = guard("requestMtu") { g.requestMtu(Protocol.REQUESTED_MTU) } == true
                startIf(requested, "requestMtu returned false")
            } as GattEvent.MtuChanged
            if (event.status != BluetoothGatt.GATT_SUCCESS) {
                log.w(TAG, "MTU request rejected (${GattStatus.describe(event.status)})")
            }
        } catch (e: GattException) {
            if (queue.isClosed) throw e
            log.w(TAG, "MTU request: ${e.message}; continuing")
        }
        log.i(TAG, "MTU $mtu")
    }

    private suspend fun requestPhy2M(g: BluetoothGatt) {
        val supported = try {
            bluetooth.adapter?.isLe2MPhySupported == true
        } catch (e: SecurityException) {
            false
        }
        try {
            queue.run("PHY", PHY_TIMEOUT_MS, { it is GattEvent.PhyChanged }) {
                guard("PHY") {
                    if (supported) {
                        g.setPreferredPhy(
                            BluetoothDevice.PHY_LE_2M_MASK,
                            BluetoothDevice.PHY_LE_2M_MASK,
                            BluetoothDevice.PHY_OPTION_NO_PREFERRED,
                        )
                    } else {
                        g.readPhy()
                    }
                }
                StartResult.Started
            }
        } catch (e: GattException) {
            // Best effort: classic ESP32 and some phones never answer.
            if (queue.isClosed) throw e
            log.d(TAG, "PHY not reported (${e.message})")
        }
    }

    private suspend fun readInfo(g: BluetoothGatt, infoChar: BluetoothGattCharacteristic): DeviceInfo {
        val read = queue.run(
            "Read INFO",
            READ_TIMEOUT_MS,
            { it is GattEvent.CharacteristicRead && it.uuid == Protocol.INFO_UUID },
        ) {
            val started = guard("readCharacteristic") { g.readCharacteristic(infoChar) } == true
            if (started) StartResult.Started else StartResult.Busy
        } as GattEvent.CharacteristicRead
        if (read.status != BluetoothGatt.GATT_SUCCESS) {
            throw GattException("Reading device info failed (${GattStatus.describe(read.status)})", read.status)
        }
        return DeviceInfoCodec.decode(read.value)
            ?: throw PermanentLinkException("Invalid device info (${read.value.size} bytes)")
    }

    private suspend fun enableNotifications(g: BluetoothGatt, txChar: BluetoothGattCharacteristic) {
        if (guard("setCharacteristicNotification") { g.setCharacteristicNotification(txChar, true) } != true) {
            throw GattException("Couldn't enable notifications")
        }
        val cccd = txChar.getDescriptor(Protocol.CCCD_UUID)
            ?: throw PermanentLinkException("Not a MusicLink device (TX can't notify)")
        val written = queue.run(
            "Enable notifications",
            WRITE_DESCRIPTOR_TIMEOUT_MS,
            { it is GattEvent.DescriptorWritten && it.uuid == Protocol.CCCD_UUID },
        ) {
            startDescriptorWrite(g, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } as GattEvent.DescriptorWritten
        if (written.status != BluetoothGatt.GATT_SUCCESS) {
            val status = written.status
            throw GattException("Enabling notifications failed (${GattStatus.describe(status)})", status)
        }
    }

    @Suppress("DEPRECATION")
    private fun startWrite(
        g: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        packet: ByteArray,
    ): StartResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val code = guard("writeCharacteristic") {
                g.writeCharacteristic(characteristic, packet, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
            }
            return if (code == null) StartResult.Failed("permission denied") else statusCodeToStart(code)
        }
        characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        characteristic.setValue(packet)
        // false means "another operation is outstanding" (or the link is gone, which the
        // disconnect callback reports separately).
        val started = guard("writeCharacteristic") { g.writeCharacteristic(characteristic) } == true
        return if (started) StartResult.Started else StartResult.Busy
    }

    @Suppress("DEPRECATION")
    private fun startDescriptorWrite(
        g: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray,
    ): StartResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val code = guard("writeDescriptor") { g.writeDescriptor(descriptor, value) }
            return if (code == null) StartResult.Failed("permission denied") else statusCodeToStart(code)
        }
        descriptor.setValue(value)
        val started = guard("writeDescriptor") { g.writeDescriptor(descriptor) } == true
        return if (started) StartResult.Started else StartResult.Busy
    }

    /** Maps the API 33+ `BluetoothStatusCodes` result of a write call. */
    private fun statusCodeToStart(code: Int): StartResult = when (code) {
        BluetoothStatusCodes.SUCCESS -> StartResult.Started
        BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY -> StartResult.Busy
        BluetoothStatusCodes.ERROR_GATT_WRITE_NOT_ALLOWED -> StartResult.Failed("write not allowed")
        BluetoothStatusCodes.ERROR_MISSING_BLUETOOTH_CONNECT_PERMISSION -> StartResult.Failed("permission denied")
        BluetoothStatusCodes.ERROR_PROFILE_SERVICE_NOT_BOUND -> StartResult.Failed("Bluetooth service not bound")
        else -> StartResult.Failed("error $code")
    }

    private fun startIf(started: Boolean, failure: String): StartResult =
        if (started) StartResult.Started else StartResult.Failed(failure)

    private fun onPhy(txPhy: Int, status: Int) {
        if (status == BluetoothGatt.GATT_SUCCESS) {
            _phy.value = when (txPhy) {
                BluetoothDevice.PHY_LE_2M -> "2M"
                BluetoothDevice.PHY_LE_CODED -> "Coded"
                else -> "1M"
            }
        }
        queue.onEvent(GattEvent.PhyChanged(txPhy, status))
    }

    private fun linkLost(reason: String, status: Int?) {
        val cause = GattException(reason, status)
        connected.completeExceptionally(cause)
        disconnected.complete(reason)
        queue.close(cause)
        incomingPackets.close()
    }

    private fun closeGatt(g: BluetoothGatt) {
        guard("disconnect") { g.disconnect() }
        // close() releases the client interface; without it Android leaks one of its few GATT
        // client slots and later connects fail with status 133.
        guard("close") { g.close() }
    }

    /** Runs a Bluetooth call, turning a revoked permission into null instead of a crash. */
    private inline fun <T> guard(what: String, block: () -> T): T? = try {
        block()
    } catch (e: SecurityException) {
        log.e(TAG, "$what: Bluetooth permission missing", e)
        null
    }

    private companion object {
        const val TAG = "GATT"
        const val PHY_TIMEOUT_MS = 1_500L
        const val DISCOVERY_TIMEOUT_MS = 15_000L
        const val READ_TIMEOUT_MS = 5_000L
        const val WRITE_DESCRIPTOR_TIMEOUT_MS = 5_000L
        const val WRITE_TIMEOUT_MS = 5_000L
        const val RSSI_TIMEOUT_MS = 2_000L
        const val MAX_WRITE_FAILURES = 3
    }
}

/** Readable names for GATT / HCI status codes seen in connection callbacks. */
internal object GattStatus {
    fun describe(status: Int): String = when (status) {
        0x00 -> "success"
        0x08 -> "connection timeout"
        0x13 -> "closed by device"
        0x16 -> "closed by phone"
        0x22 -> "LMP response timeout"
        0x3E -> "failed to establish"
        0x85 -> "GATT_ERROR 133"
        0x101 -> "GATT failure"
        else -> "status $status"
    }
}
