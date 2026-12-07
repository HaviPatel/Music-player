package com.havi.musiclink.core.ble

import android.annotation.SuppressLint
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.ParcelUuid
import android.os.SystemClock
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.ScanState
import com.havi.musiclink.core.model.ScannedDevice
import com.havi.musiclink.core.protocol.Protocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * BLE scanner for the device picker. Runs on [scope] (main thread): results are deduplicated by
 * address and entries unseen for [STALE_AFTER_MS] are pruned.
 *
 * Android silently returns nothing after more than 5 scan starts in 30 s, and the UI restarts
 * scans freely, so radio scan starts are rationed:
 * - [start] while a scan with the same filter is running only extends it by [SCAN_DURATION_MS];
 * - [stop] ends the scan for the UI at once but keeps the radio scan for [STOP_LINGER_MS], so a
 *   quick restart reuses it ([stopNow] is immediate, for connecting and Bluetooth off);
 * - [ScanThrottle] defers a start that would exceed the budget (the UI keeps seeing a scan).
 */
@SuppressLint("MissingPermission") // start() checks the scan permission; stopping tolerates its loss.
internal class BleScanner(
    private val scope: CoroutineScope,
    private val log: CoreLog,
    private val bluetooth: BluetoothEnvironment,
    private val settings: StateFlow<AppSettings>,
    /** True while the ESP32 link is up: scan at BALANCED then so artwork transfers keep their airtime. */
    private val linkBusy: () -> Boolean,
) {
    private val _state = MutableStateFlow(ScanState())
    val state: StateFlow<ScanState> = _state.asStateFlow()

    private val devices = LinkedHashMap<String, ScannedDevice>()
    private val throttle = ScanThrottle()

    // The radio scan (can outlive the UI's scan by STOP_LINGER_MS).
    private var scanner: BluetoothLeScanner? = null
    private var callback: ScanCallback? = null
    private var callbackShowsAll = false
    private var pruner: Job? = null

    // The scan the UI asked for.
    private var wanted = false
    private var deadline: Job? = null
    private var deferredStart: Job? = null
    private var linger: Job? = null

    init {
        scope.launch {
            bluetooth.adapterOn.collect { on ->
                if (on) return@collect
                val wasWanted = wanted
                if (wasWanted || callback != null || deferredStart != null) stopNow()
                if (wasWanted) _state.update { it.copy(error = "Bluetooth is off") }
            }
        }
        scope.launch {
            settings.map { it.showAllDevices }.distinctUntilChanged().drop(1).collect {
                // Different filter: this needs a new radio scan.
                stopRadio()
                if (wanted) {
                    devices.clear()
                    begin()
                }
            }
        }
    }

    /** Starts a scan, or extends the running one, for [SCAN_DURATION_MS]. Cheap to call repeatedly. */
    fun start() {
        linger?.cancel()
        linger = null
        if (callback != null && callbackShowsAll == settings.value.showAllDevices) {
            wanted = true
            armDeadline()
            _state.update { it.copy(isScanning = true, error = null) }
            return
        }
        if (wanted && deferredStart != null) return // already waiting for the throttle window
        stopRadio()
        devices.clear()
        begin()
    }

    /** Ends the scan for the UI now; the radio scan stops a few seconds later unless [start] reuses it. */
    fun stop() {
        cancelPending()
        if (wanted) {
            wanted = false
            _state.update { it.copy(isScanning = false) }
        }
        if (callback != null && linger == null) {
            linger = scope.launch {
                delay(STOP_LINGER_MS)
                linger = null
                stopRadio()
            }
        }
    }

    /** Stops everything immediately (before connecting, when Bluetooth goes off). */
    fun stopNow() {
        cancelPending()
        linger?.cancel()
        linger = null
        wanted = false
        stopRadio()
        _state.update { it.copy(isScanning = false) }
    }

    private fun begin() {
        cancelPending()
        val error = precheck()
        if (error != null) {
            wanted = false
            _state.update { it.copy(isScanning = false, error = error) }
            return
        }
        wanted = true
        _state.update { it.copy(isScanning = true, error = null, devices = sortedDevices()) }
        val waitMs = throttle.delayBeforeStart(SystemClock.elapsedRealtime())
        if (waitMs > 0) {
            log.i(TAG, "Android limits scan starts; starting in ${(waitMs + 999) / 1000} s")
            deferredStart = scope.launch {
                delay(waitMs + THROTTLE_MARGIN_MS)
                deferredStart = null
                if (wanted) startRadio()
            }
            return
        }
        startRadio()
    }

    private fun startRadio() {
        val error = precheck()
        val leScanner = if (error == null) bluetooth.adapter?.bluetoothLeScanner else null
        if (leScanner == null) {
            fail(error ?: "Bluetooth is off")
            return
        }
        val showAll = settings.value.showAllDevices
        val filters = if (showAll) {
            emptyList()
        } else {
            listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(Protocol.SERVICE_UUID)).build())
        }
        val mode = if (linkBusy()) ScanSettings.SCAN_MODE_BALANCED else ScanSettings.SCAN_MODE_LOW_LATENCY
        val scanSettings = ScanSettings.Builder().setScanMode(mode).build()
        // Callbacks may arrive on a binder thread; hop onto the scanner's scope (main thread).
        val newCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult?) {
                val source = this
                if (result != null) scope.launch { onResult(source, result) }
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>?) {
                val source = this
                val batch = results?.toList() ?: return
                scope.launch { batch.forEach { onResult(source, it) } }
            }

            override fun onScanFailed(errorCode: Int) {
                val source = this
                scope.launch { if (source === callback) onFailed(errorCode) }
            }
        }
        try {
            leScanner.startScan(filters, scanSettings, newCallback)
        } catch (e: SecurityException) {
            log.e(TAG, "Scan not permitted", e)
            fail("Bluetooth permission missing")
            return
        } catch (e: IllegalStateException) {
            // Thrown when the adapter turns off between the checks above and startScan.
            fail("Bluetooth is off")
            return
        }
        throttle.recordStart(SystemClock.elapsedRealtime())
        scanner = leScanner
        callback = newCallback
        callbackShowsAll = showAll
        pruner = scope.launch {
            while (true) {
                delay(PRUNE_INTERVAL_MS)
                prune()
            }
        }
        armDeadline()
        log.i(TAG, if (showAll) "Scanning for all BLE devices" else "Scanning for MusicLink devices")
    }

    private fun armDeadline() {
        deadline?.cancel()
        deadline = scope.launch {
            delay(SCAN_DURATION_MS)
            log.i(TAG, "Scan finished (${devices.size} found)")
            stop()
        }
    }

    private fun cancelPending() {
        deadline?.cancel()
        deadline = null
        deferredStart?.cancel()
        deferredStart = null
    }

    private fun precheck(): String? = when {
        !bluetooth.isSupported -> "This phone doesn't support Bluetooth LE"
        !bluetooth.hasScanPermission() -> "Allow Nearby devices / Bluetooth permission to scan"
        !bluetooth.isEnabledNow() -> "Bluetooth is off"
        bluetooth.isLocationRequiredButOff() -> "Turn on Location: Android needs it to scan for Bluetooth devices"
        else -> null
    }

    private fun fail(message: String) {
        cancelPending()
        wanted = false
        stopRadio()
        _state.update { it.copy(isScanning = false, error = message) }
    }

    private fun stopRadio() {
        pruner?.cancel()
        pruner = null
        val cb = callback ?: return
        callback = null
        try {
            if (bluetooth.isEnabledNow()) scanner?.stopScan(cb)
        } catch (e: SecurityException) {
            log.w(TAG, "Couldn't stop scan", e)
        } catch (e: IllegalStateException) {
            // Adapter already off: the scan is gone anyway.
        }
        scanner = null
    }

    private fun onResult(source: ScanCallback, result: ScanResult) {
        // Results of a stopped (or restarted) scan can still be queued; ignore them.
        if (source !== callback) return
        val address = result.device?.address ?: return
        val record = result.scanRecord
        val isMusicLink = record?.serviceUuids?.any { it.uuid == Protocol.SERVICE_UUID } == true
        val name = record?.deviceName?.takeIf { it.isNotBlank() }
            ?: try {
                result.device?.name
            } catch (e: SecurityException) {
                null
            }
            ?: devices[address]?.name
        devices[address] = ScannedDevice(
            address = address,
            name = name,
            rssi = result.rssi,
            isMusicLink = isMusicLink || devices[address]?.isMusicLink == true,
            lastSeenAt = SystemClock.elapsedRealtime(),
        )
        publish()
    }

    private fun onFailed(errorCode: Int) {
        val message = when (errorCode) {
            SCAN_FAILED_ALREADY_STARTED -> "A scan is already running"
            SCAN_FAILED_APPLICATION_REGISTRATION_FAILED -> "Couldn't start scanning; try turning Bluetooth off and on"
            SCAN_FAILED_INTERNAL_ERROR -> "Bluetooth internal error while scanning"
            SCAN_FAILED_FEATURE_UNSUPPORTED -> "This phone doesn't support BLE scanning"
            SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES -> "Bluetooth is out of resources; try again in a moment"
            SCAN_FAILED_SCANNING_TOO_FREQUENTLY -> "Scanning too often; wait 30 seconds and try again"
            else -> "Scan failed (error $errorCode)"
        }
        log.w(TAG, message)
        callback = null // the stack already dropped this scan
        fail(message)
    }

    private fun prune() {
        val cutoff = SystemClock.elapsedRealtime() - STALE_AFTER_MS
        if (devices.values.removeAll { it.lastSeenAt < cutoff }) publish()
    }

    private fun publish() {
        _state.update { it.copy(devices = sortedDevices(), error = null) }
    }

    private fun sortedDevices(): List<ScannedDevice> = devices.values.sortedWith(
        compareByDescending<ScannedDevice> { it.isMusicLink }.thenByDescending { it.rssi },
    )

    private companion object {
        const val TAG = "Scan"
        const val SCAN_DURATION_MS = 30_000L
        const val STALE_AFTER_MS = 10_000L
        const val PRUNE_INTERVAL_MS = 1_000L
        const val STOP_LINGER_MS = 5_000L
        const val THROTTLE_MARGIN_MS = 250L

        // ScanCallback.SCAN_FAILED_* (the last two are only public constants on newer SDKs).
        const val SCAN_FAILED_ALREADY_STARTED = 1
        const val SCAN_FAILED_APPLICATION_REGISTRATION_FAILED = 2
        const val SCAN_FAILED_INTERNAL_ERROR = 3
        const val SCAN_FAILED_FEATURE_UNSUPPORTED = 4
        const val SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES = 5
        const val SCAN_FAILED_SCANNING_TOO_FREQUENTLY = 6
    }
}
