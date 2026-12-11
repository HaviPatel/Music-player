package com.havi.musiclink.core.media

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/**
 * Where the phone's sound goes, for the display link's pacing (LinkEngine / BulkPacing): only
 * Bluetooth audio shares the radio with the display. Thread-safe reads; kept up to date by the
 * system's device callbacks, so asking costs nothing.
 */
internal class AudioRoute(context: Context) {
    private val audio: AudioManager? = context.getSystemService(AudioManager::class.java)

    /** Bluetooth headphones, earbuds, speakers or hearing aids are connected (true when unknown). */
    @Volatile
    var bluetooth: Boolean = true
        private set

    init {
        refresh()
        audio?.registerAudioDeviceCallback(
            object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refresh()
                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refresh()
            },
            Handler(Looper.getMainLooper()),
        )
    }

    /** Some app is playing music right now (the system's own view, independent of the player's session). */
    fun musicActive(): Boolean = try {
        audio?.isMusicActive == true
    } catch (e: RuntimeException) {
        false
    }

    private fun refresh() {
        bluetooth = try {
            audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any { it.type in BLUETOOTH_TYPES } ?: true
        } catch (e: RuntimeException) {
            true
        }
    }

    private companion object {
        // (plain ints: the newer ones are simply never reported by older Android versions)
        val BLUETOOTH_TYPES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, // 8
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, // 7
            23, // TYPE_HEARING_AID
            26, // TYPE_BLE_HEADSET (LE Audio earbuds)
            27, // TYPE_BLE_SPEAKER
            30, // TYPE_BLE_BROADCAST
        )
    }
}
