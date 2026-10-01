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
 * address, entries unseen for [STALE_AFTER_MS] are pruned, and the scan stops after [SCAN_DURATION_MS].
 */
@SuppressLint("MissingPermission") // start() checks the scan permission; stop() tolerates its loss.
internal class BleScanner(
    private val scope: CoroutineScope,
    private val log: CoreLog,
    private val bluetooth: BluetoothEnvironment,
    private val settings: StateFlow<AppSettings>,
) {
    private val _state = MutableStateFlow(ScanState())
    val state: StateFlow<ScanState> = _state.asStateFlow()

    private val devices = LinkedHashMap<String, ScannedDevice>()
    private var scanner: BluetoothLeScanner? = null
    private var callback: ScanCallback? = null
    private var timer: Job? = null

    init {
        scope.launch {
            bluetooth.adapterOn.collect { on ->
                if (!on && callback != null) {
                    stopInternal()
                    _state.update { it.copy(isScanning = false, error = "Bluetooth is off") }
                }
            }
        }
        scope.launch {
            settings.map { it.showAllDevices }.distinctUntilChanged().drop(1).collect {
                if (callback != null) start()
            }
        }
    }

    fun start() {
        stopInternal()
        devices.clear()
        val error = when {
            !bluetooth.isSupported -> "This phone doesn't support Bluetooth LE"
            !bluetooth.hasScanPermission() -> "Allow Nearby devices / Bluetooth permission to scan"
            !bluetooth.isEnabledNow() -> "Bluetooth is off"
            bluetooth.isLocationRequiredButOff() -> "Turn on Location: Android needs it to scan for Bluetooth devices"
            else -> null
        }
        val leScanner = if (error == null) bluetooth.adapter?.bluetoothLeScanner else null
        if (leScanner == null) {
            _state.value = ScanState(isScanning = false, error = error ?: "Bluetooth is off")
            return
        }

        val showAll = settings.value.showAllDevices
        val filters = if (showAll) {
            emptyList()
        } else {
            listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(Protocol.SERVICE_UUID)).build())
        }
        val scanSettings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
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
            _state.value = ScanState(isScanning = false, error = "Bluetooth permission missing")
            return
        } catch (e: IllegalStateException) {
            // Thrown when the adapter turns off between the checks above and startScan.
            _state.value = ScanState(isScanning = false, error = "Bluetooth is off")
            return
        }
        scanner = leScanner
        callback = newCallback
        _state.value = ScanState(isScanning = true)
        log.i(TAG, if (showAll) "Scanning for all BLE devices" else "Scanning for MusicLink devices")

        timer = scope.launch {
            val startedAt = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - startedAt < SCAN_DURATION_MS) {
                delay(PRUNE_INTERVAL_MS)
                prune()
            }
            log.i(TAG, "Scan finished (${devices.size} found)")
            stop()
        }
    }

    fun stop() {
        stopInternal()
        _state.update { it.copy(isScanning = false) }
    }

    private fun stopInternal() {
        timer?.cancel()
        timer = null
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
        callback = null
        timer?.cancel()
        timer = null
        _state.update { it.copy(isScanning = false, error = message) }
    }

    private fun prune() {
        val cutoff = SystemClock.elapsedRealtime() - STALE_AFTER_MS
        if (devices.values.removeAll { it.lastSeenAt < cutoff }) publish()
    }

    private fun publish() {
        val sorted = devices.values.sortedWith(
            compareByDescending<ScannedDevice> { it.isMusicLink }.thenByDescending { it.rssi },
        )
        _state.update { it.copy(devices = sorted, error = null) }
    }

    private companion object {
        const val TAG = "Scan"
        const val SCAN_DURATION_MS = 30_000L
        const val STALE_AFTER_MS = 10_000L
        const val PRUNE_INTERVAL_MS = 1_000L

        // ScanCallback.SCAN_FAILED_* (the last two are only public constants on newer SDKs).
        const val SCAN_FAILED_ALREADY_STARTED = 1
        const val SCAN_FAILED_APPLICATION_REGISTRATION_FAILED = 2
        const val SCAN_FAILED_INTERNAL_ERROR = 3
        const val SCAN_FAILED_FEATURE_UNSUPPORTED = 4
        const val SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES = 5
        const val SCAN_FAILED_SCANNING_TOO_FREQUENTLY = 6
    }
}
