package com.havi.musiclink.core.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.havi.musiclink.core.MusicLinkRepository

/**
 * PackageInstaller's answers for an in-app update (AppUpdater): shows Android's "Update this app?"
 * question when it needs the user, and reports the outcome.
 */
class AppInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            val repository = MusicLinkRepository.from(context)
            when {
                confirm == null -> repository?.onAppInstallStatus(
                    PackageInstaller.STATUS_FAILURE,
                    "Android didn't send the update question; tap Install again.",
                )
                repository != null -> repository.onAppInstallConfirm(confirm)
                else -> runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            return
        }
        MusicLinkRepository.from(context)?.onAppInstallStatus(status, message)
    }

    companion object {
        const val ACTION = "com.havi.musiclink.APP_INSTALL_STATUS"
    }
}
