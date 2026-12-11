package com.havi.musiclink.core.ble

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.os.SystemClock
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

        /** The link was up for [upMillis] and went down. */
        data class Ended(override val reason: String, val upMillis: Long) : Outcome

        /** Couldn't establish the link; worth retrying. */
        data class Failed(override val reason: String) : Outcome

        /** Retrying won't help (not a MusicLink device, incompatible firmware, no permission). */
        data class Permanent(override val reason: String) : Outcome
    }

    /** Guards target / [_active] / [_state] transitions made outside the link thread. */
    private val lock = Any()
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
            target.collectLatest { t ->
                if (t == null) return@collectLatest
                try {
                    maintain(t)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // Never let one bad session kill the loop for good.
                    log.e(TAG, "Connection loop failed", e)
                    finish(t, "Internal error")
                }
            }
        }
    }

    /**
     * Connects to [device]. Restarts any current attempt (so a reconnect waiting out its backoff
     * retries now), except when that device is already connected.
     */
    fun connect(device: BleDevice) {
        synchronized(lock) {
            val current = target.value
            val sameDevice = current != null && current.device.address == device.address
            if (sameDevice && _state.value is ConnectionState.Connected) return
            target.value = Target(device)
            _active.value = true
        }
    }

    /**
     * Stops connecting and drops the link. The state becomes [ConnectionState.Disconnected] for
     * [device] with [reason], or [ConnectionState.Idle] when [device] is null (forgotten).
     */
    fun stop(device: BleDevice?, reason: String?) {
        synchronized(lock) {
            target.value = null
            _active.value = false
        }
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
        val policy = ReconnectPolicy(STABLE_LINK_MS, AUTO_CONNECT_AFTER_FAILURES, MAX_BACKOFF_MS)
        while (true) {
            if (!bluetooth.adapterOn.value) {
                publish(t, ConnectionState.Connecting(device, policy.attempt))
                log.i(TAG, "Waiting for Bluetooth to turn on")
                bluetooth.adapterOn.first { it }
                policy.reset()
                delay(ADAPTER_SETTLE_MS)
            }

            publish(t, ConnectionState.Connecting(device, policy.attempt))
            val outcome = connectOnce(t, policy.useAutoConnect)
            when (outcome) {
                is Outcome.Permanent -> {
                    log.e(TAG, "${device.displayName}: ${outcome.reason}")
                    finish(t, outcome.reason)
                    return
                }
                is Outcome.Ended -> {
                    val upSeconds = outcome.upMillis / 1000
                    log.i(TAG, "Link to ${device.displayName} ended after $upSeconds s: ${outcome.reason}")
                    policy.onLinkEnded(outcome.upMillis)
                }
                is Outcome.Failed -> {
                    log.w(TAG, "Attempt ${policy.attempt} to reach ${device.displayName} failed: ${outcome.reason}")
                    policy.onConnectFailed()
                }
            }

            if (stopRetrying(t, outcome, policy)) return

            publish(t, ConnectionState.Connecting(device, policy.attempt))
            // Wake early if Bluetooth goes off meanwhile: the top of the loop then waits for it.
            withTimeoutOrNull(policy.backoffMs()) { bluetooth.adapterOn.first { !it } }
            // Auto-reconnect may have been switched off during the wait.
            if (stopRetrying(t, outcome, policy)) return
        }
    }

    /** Without auto-reconnect: a lost link ends, and a Connect tap gets [MANUAL_MAX_ATTEMPTS] tries. */
    private fun stopRetrying(t: Target, outcome: Outcome, policy: ReconnectPolicy): Boolean {
        if (settings.value.autoReconnect) return false
        if (outcome is Outcome.Ended) {
            finish(t, "Connection lost")
            return true
        }
        if (policy.failures >= MANUAL_MAX_ATTEMPTS) {
            finish(t, outcome.reason)
            return true
        }
        return false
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
        var linkUpAt = 0L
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
                    linkUpAt = SystemClock.elapsedRealtime()
                    publish(t, ConnectionState.Connected(t.device, setup.info, setup.mtu))
                    log.i(TAG, "Connected to ${t.device.displayName} (MTU ${setup.mtu})")
                    val reason = engine.runSession(client, setup)
                    Outcome.Ended(reason, SystemClock.elapsedRealtime() - linkUpAt)
                } finally {
                    watchdog.cancel()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: PermanentLinkException) {
            Outcome.Permanent(e.message ?: "Connection refused")
        } catch (e: Throwable) {
            val reason = e.message ?: e.javaClass.simpleName
            if (e !is GattException) log.e(TAG, "Unexpected error on the link", e)
            if (linkUpAt != 0L) {
                Outcome.Ended(reason, SystemClock.elapsedRealtime() - linkUpAt)
            } else {
                Outcome.Failed(reason)
            }
        } finally {
            client.close()
        }
    }

    /** State writes from the loop only count while [t] is still the current target. */
    private fun publish(t: Target, state: ConnectionState) {
        if (target.value === t) _state.value = state
    }

    /** Gives up on [t], unless a newer connect() already replaced it. */
    private fun finish(t: Target, reason: String) {
        synchronized(lock) {
            if (!target.compareAndSet(t, null)) return
            _active.value = false
            _state.value = ConnectionState.Disconnected(t.device, reason)
        }
    }

    private fun withAdapter(state: ConnectionState, adapterOn: Boolean): ConnectionState =
        if (!adapterOn && state !is ConnectionState.Idle) ConnectionState.BluetoothOff else state

    private companion object {
        const val TAG = "Link"
        const val DIRECT_CONNECT_TIMEOUT_MS = 20_000L
        const val AUTO_CONNECT_TIMEOUT_MS = 10 * 60_000L
        const val AUTO_CONNECT_AFTER_FAILURES = 3
        const val MANUAL_MAX_ATTEMPTS = 3
        const val MAX_BACKOFF_MS = 30_000L

        /** A link shorter than this counts as a failed attempt for the backoff. */
        const val STABLE_LINK_MS = 30_000L
        const val ADAPTER_SETTLE_MS = 750L
    }
}
