package com.havi.musiclink.core.ble

// Pure Kotlin (no android.*): unit-tested on the JVM. Values are BluetoothGatt.GATT_* / HCI codes.

/** GATT / HCI status codes seen in Bluetooth callbacks. */
internal object GattStatus {
    const val SUCCESS = 0x00

    /** BluetoothGatt.GATT_CONNECTION_CONGESTED. */
    const val CONNECTION_CONGESTED = 0x8F

    /**
     * Whether a write-without-response packet was taken by the stack. CONGESTED is reported when
     * the stack queued the packet but its buffers are filling up: the packet still goes out, so
     * re-sending it would duplicate it on the device.
     */
    fun writeAccepted(status: Int): Boolean = status == SUCCESS || status == CONNECTION_CONGESTED

    fun describe(status: Int): String = when (status) {
        SUCCESS -> "success"
        0x08 -> "connection timeout"
        0x13 -> "closed by device"
        0x16 -> "closed by phone"
        0x22 -> "LMP response timeout"
        0x3E -> "failed to establish"
        0x85 -> "GATT_ERROR 133"
        CONNECTION_CONGESTED -> "connection congested"
        0x101 -> "GATT failure"
        else -> "status $status"
    }
}
