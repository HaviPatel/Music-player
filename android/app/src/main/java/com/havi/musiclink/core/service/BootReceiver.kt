package com.havi.musiclink.core.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.havi.musiclink.core.MusicLinkRepository

/** Restores the link after a reboot or an app update (if "Start on boot" is on and a device is saved). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        MusicLinkRepository.from(context)?.onBootOrUpdate(action)
    }
}
