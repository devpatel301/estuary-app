package chat.estuary.calls

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import chat.estuary.EstuaryApplication
import chat.estuary.R

/**
 * Keeps a call (Matrix, or WhatsApp in Estuary) going while Estuary is in the background (Android stops the microphone
 * and camera of apps without a foreground service), with an ongoing-call notification to get
 * back to the call or hang up. Runs from when [CallActivity] joins a call until it leaves.
 */
class CallService : Service() {

    companion object {
        private const val ACTION_START = "chat.estuary.action.CALL_START"
        private const val ACTION_HANG_UP = "chat.estuary.action.CALL_HANG_UP"
        private const val EXTRA_NAME = "name"
        private const val CHANNEL = "ongoing_call"
        private const val NOTIFICATION_ID = 4712

        /** Starts it for the call in [name] (from the call screen, which is in front). */
        fun start(context: Context, name: String) {
            val intent = Intent(context, CallService::class.java).setAction(ACTION_START).putExtra(EXTRA_NAME, name)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CallService::class.java))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HANG_UP -> {
                ActiveCall.hangUp(application as EstuaryApplication)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> show(intent.getStringExtra(EXTRA_NAME).orEmpty())
            // Restarted by Android without a call to keep going.
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun show(name: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.call_ongoing_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val hangUp = PendingIntent.getService(
            this,
            1,
            Intent(this, CallService::class.java).setAction(ACTION_HANG_UP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val person = Person.Builder().setName(name.ifBlank { getString(R.string.call_action) }).setImportant(true).build()
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_call)
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setStyle(NotificationCompat.CallStyle.forOngoingCall(person, hangUp))
            .build()
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        // The camera type needs the camera permission; voice calls run without it.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, types)
        } catch (_: RuntimeException) {
            // Not allowed now (e.g. started from the background): the call goes on while in front.
            stopSelf()
        }
    }
}
