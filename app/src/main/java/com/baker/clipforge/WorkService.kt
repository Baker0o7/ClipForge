package com.baker.clipforge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log

/**
 * Runs while a video is being exported or processed, so that Android does not stop the app
 * part way through when it is in the background. The work itself stays in the view model.
 */
class WorkService : Service() {
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("work", "Exports and processing", NotificationManager.IMPORTANCE_LOW)
            )
            val open = PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = Notification.Builder(this, "work")
                .setSmallIcon(R.drawable.ic_foreground)
                .setContentTitle("ClipForge is working on your video")
                .setContentIntent(open)
                .setProgress(0, 0, true)
                .setOngoing(true)
                .build()
            val type = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            startForeground(1, notification, type)
            if (awake == null) {
                awake = getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ClipForge:work")
                    .apply { acquire(60 * 60_000L) }
            }
        } catch (e: Exception) {
            // The work carries on without the protection.
            Log.w("ClipForge", "Could not stay in the foreground", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Android 15 limits how long this may run, and stops the app if it is ignored. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        awake?.takeIf { it.isHeld }?.release()
        awake = null
    }
}
