package com.example.estuary.service

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.estuary.MainActivity
import com.example.estuary.R
import com.example.estuary.notifications.ChatNotifier
import kotlin.time.Duration

/**
 * The `specialUse` foreground service that keeps the core's connections open while the app is
 * not on screen. Android 15+ cuts the network of background apps within seconds and freezes them,
 * which would, for example, drop the WhatsApp link socket while the user types the pairing code
 * into WhatsApp.
 *
 * Milestone 3 runs it only on demand ([keepAlive] / [release]); milestone 5 makes it the
 * long-running owner of the core with message notifications.
 */
class SyncService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val stopNow = Runnable { stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RELEASE -> {
                val delayMs = intent.getLongExtra(EXTRA_DELAY_MS, 0)
                handler.removeCallbacks(stopNow)
                if (delayMs > 0) handler.postDelayed(stopNow, delayMs) else stopSelf()
            }
            else -> {
                handler.removeCallbacks(stopNow)
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            }
        }
        // On demand only for now: don't come back by ourselves after the process dies.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(stopNow)
        super.onDestroy()
    }

    private fun notification() = NotificationCompat.Builder(this, ChatNotifier.CHANNEL_CONNECTION)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(getString(R.string.service_linking_title))
        .setContentText(getString(R.string.service_linking_text))
        .setOngoing(true)
        .setSilent(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setContentIntent(
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .build()

    companion object {
        private const val TAG = "SyncService"
        private const val NOTIFICATION_ID = 0x5e1
        private const val ACTION_KEEP_ALIVE = "com.example.estuary.action.KEEP_ALIVE"
        private const val ACTION_RELEASE = "com.example.estuary.action.RELEASE"
        private const val EXTRA_DELAY_MS = "com.example.estuary.extra.DELAY_MS"

        /** Keeps connections alive until [release]. Call while the app is on screen. */
        fun keepAlive(context: Context) {
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, SyncService::class.java).setAction(ACTION_KEEP_ALIVE),
                )
            } catch (e: IllegalStateException) {
                // Not allowed from the background (ForegroundServiceStartNotAllowedException).
                Log.w(TAG, "cannot start the foreground service", e)
            }
        }

        /** Stops the service, after [delay] (e.g. to let a history import finish). */
        fun release(context: Context, delay: Duration = Duration.ZERO) {
            if (delay <= Duration.ZERO) {
                context.stopService(Intent(context, SyncService::class.java))
                return
            }
            try {
                context.startService(
                    Intent(context, SyncService::class.java)
                        .setAction(ACTION_RELEASE)
                        .putExtra(EXTRA_DELAY_MS, delay.inWholeMilliseconds),
                )
            } catch (e: IllegalStateException) {
                // The service isn't running (and we're in the background): nothing to release.
                Log.w(TAG, "cannot schedule the service stop", e)
            }
        }
    }
}
