package com.example.estuary.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Starts [SyncService] after a reboot or an app update, so messages keep arriving without
 * opening the app. The service stops itself if there are no accounts.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            SyncService.start(context)
        }
    }
}
