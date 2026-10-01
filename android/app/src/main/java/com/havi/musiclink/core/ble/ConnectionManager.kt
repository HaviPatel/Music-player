package com.havi.musiclink.core.ble

import android.bluetooth.BluetoothAdapter
import android.content.Context
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.link.LinkEngine
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.BleDevice
import com.havi.musiclink.core.model.ConnectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps the link to the chosen device up: connect, run a link session until it drops, back off
 * (1, 2, 4 … 30 s) and retry while [AppSettings.autoReconnect] is on. After a few failed direct
 * connects it switches to `autoConnect = true`, which lets the Bluetooth controller wait for the
 * device to come back into range without us polling.
 *
 * Runs on [scope], which must be single-threaded: every [_state] write happens there.
 */
internal class ConnectionManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val log: CoreLog,
    private val bluetooth: BluetoothEnvironment,
    private val settings: StateFlow<AppSettings>,
    private val engine: LinkEngine,
    /** The remembered device at startup (shown as disconnected until something connects). */
    initialDevice: BleDevice?,
) {
    /** A connect request; a new instance (even for the same device) restarts the loop. */
    private class Target(val device: BleDevice)

    private sealed interface Outcome {
        val reason: String

        /** The link was up and went down. */
        data class Ended(override val reason: String) : Outcome

        /** Couldn't establish the link; worth retrying. */
        data class Failed(override val reason: String) : Outcome

        /** Retrying won't help (not a MusicLink device, incompatible firmware, no permission). */
        data class Permanent(override val reason: String) : Outcome
    }

    private val target = MutableStateFlow<Target?>(null)
    private val _state = MutableStateFlow(
        if (initialDevice == null) ConnectionState.Idle else ConnectionState.Disconnected(initialDevice),
    )

    /** Connection state; any non-idle state reads as [ConnectionState.BluetoothOff] while the adapter is off. */
    val state: StateFlow<ConnectionState> = combine(_state, bluetooth.adapterOn, ::withAdapter)
        .stateIn(scope, SharingStarted.Eagerly, withAdapter(_state.value, bluetooth.adapterOn.value))

    private val _active = MutableStateFlow(false)

    /**
     * True while we are connected or trying to be; the foreground service mirrors this. Updated
     * synchronously by [connect]/[stop] so a service started right after [connect] sees it.
     */
    val active: StateFlow<Boolean> = _active.asStateFlow()

    val isActive: Boolean get() = target.value != null

    init {
        scope.launch {
            target.collectLatest { t -> if (t != null) maintain(t) }
        }
    }

    /**
     * Connects to [device]. Restarts any current attempt (so a reconnect waiting out its backoff
     * retries now), except when that device is already connected.
     */
    fun connect(device: BleDevice) {
        val current = target.value
        val sameDevice = current != null && current.device.address == device.address
        if (sameDevice && _state.value is ConnectionState.Connected) return
        target.value = Target(device)
        _active.value = true
    }

    /**
     * Stops connecting and drops the link. The state becomes [ConnectionState.Disconnected] for
     * [device] with [reason], or [ConnectionState.Idle] when [device] is null (forgotten).
     */
    fun stop(device: BleDevice?, reason: String?) {
        target.value = null
        _active.value = false
        // Queued behind whatever the (now cancelled) loop is doing on the single-threaded scope,
        // so no late write from it can overwrite this.
        scope.launch {
            if (target.value == null) {
                _state.value = if (device == null) {
                    ConnectionState.Idle
                } else {
                    ConnectionState.Disconnected(device, reason)
                }
            }
        }
    }

    private suspend fun maintain(t: Target) {
        val device = t.device
        var attempt = 1
        var failures = 0
        while (true) {
            if (!bluetooth.adapterOn.value) {
                publish(t, ConnectionState.Connecting(device, attempt))
                log.i(TAG, "Waiting for Bluetooth to turn on")
                bluetooth.adapterOn.first { it }
                attempt = 1
                failures = 0
                delay(ADAPTER_SETTLE_MS)
            }

            publish(t, ConnectionState.Connecting(device, attempt))
            val useAutoConnect = failures >= AUTO_CONNECT_AFTER_FAILURES
            val outcome = connectOnce(t, useAutoConnect)
            when (outcome) {
                is Outcome.Permanent -> {
                    log.e(TAG, "${device.displayName}: ${outcome.reason}")
                    finish(t, outcome.reason)
                    return
                }
                is Outcome.Ended -> {
                    log.i(TAG, "Link to ${device.displayName} ended: ${outcome.reason}")
                    attempt = 1
                    failures = 0
                }
                is Outcome.Failed -> {
                    log.w(TAG, "Attempt $attempt to reach ${device.displayName} failed: ${outcome.reason}")
                    attempt++
                    failures++
                }
            }

            if (!settings.value.autoReconnect) {
                if (outcome is Outcome.Ended) {
                    finish(t, "Connection lost")
                    return
                }
                if (failures >= MANUAL_MAX_ATTEMPTS) {
                    finish(t, outcome.reason)
                    return
                }
            }

            val waitMs = backoffMs(failures)
            publish(t, ConnectionState.Connecting(device, attempt))
            // Wake early if Bluetooth goes off meanwhile: the top of the loop then waits for it.
            withTimeoutOrNull(waitMs) { bluetooth.adapterOn.first { !it } }
        }
    }

    private suspend fun connectOnce(t: Target, useAutoConnect: Boolean): Outcome {
        val adapter = bluetooth.adapter ?: return Outcome.Permanent("Bluetooth not available")
        if (!bluetooth.hasConnectPermission()) return Outcome.Permanent("Bluetooth permission not granted")
        if (!BluetoothAdapter.checkBluetoothAddress(t.device.address)) {
            return Outcome.Permanent("Invalid device address ${t.device.address}")
        }
        val remote = try {
            adapter.getRemoteDevice(t.device.address)
        } catch (e: IllegalArgumentException) {
            return Outcome.Permanent("Invalid device address ${t.device.address}")
        }
        if (useAutoConnect) log.i(TAG, "Waiting for ${t.device.displayName} to come into range")

        val client = GattClient(context, remote, bluetooth, log)
        var linkUp = false
        return try {
            coroutineScope {
                // Turning Bluetooth off doesn't reliably produce a disconnect callback.
                val watchdog = launch {
                    bluetooth.adapterOn.first { !it }
                    client.close()
                }
                try {
                    val timeout = if (useAutoConnect) AUTO_CONNECT_TIMEOUT_MS else DIRECT_CONNECT_TIMEOUT_MS
                    val setup = client.connect(useAutoConnect, timeout)
                    linkUp = true
                    publish(t, ConnectionState.Connected(t.device, setup.info, setup.mtu))
                    log.i(TAG, "Connected to ${t.device.displayName} (MTU ${setup.mtu})")
                    Outcome.Ended(engine.runSession(client, setup))
                } finally {
                    watchdog.cancel()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: PermanentLinkException) {
            Outcome.Permanent(e.message ?: "Connection refused")
        } catch (e: Exception) {
            val reason = e.message ?: e.javaClass.simpleName
            if (linkUp) Outcome.Ended(reason) else Outcome.Failed(reason)
        } finally {
            client.close()
        }
    }

    /** State writes from the loop only count while [t] is still the current target. */
    private fun publish(t: Target, state: ConnectionState) {
        if (target.value === t) _state.value = state
    }

    private fun finish(t: Target, reason: String) {
        if (target.value !== t) return
        target.value = null
        _active.value = false
        _state.value = ConnectionState.Disconnected(t.device, reason)
    }

    private fun withAdapter(state: ConnectionState, adapterOn: Boolean): ConnectionState =
        if (!adapterOn && state !is ConnectionState.Idle) ConnectionState.BluetoothOff else state

    private fun backoffMs(failures: Int): Long =
        (1_000L shl (failures - 1).coerceIn(0, 5)).coerceAtMost(MAX_BACKOFF_MS)

    private companion object {
        const val TAG = "Link"
        const val DIRECT_CONNECT_TIMEOUT_MS = 20_000L
        const val AUTO_CONNECT_TIMEOUT_MS = 10 * 60_000L
        const val AUTO_CONNECT_AFTER_FAILURES = 3
        const val MANUAL_MAX_ATTEMPTS = 3
        const val MAX_BACKOFF_MS = 30_000L
        const val ADAPTER_SETTLE_MS = 750L
    }
}
