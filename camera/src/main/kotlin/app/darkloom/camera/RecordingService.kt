package app.darkloom.camera

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder
import android.os.PowerManager
import android.util.Log

/**
 * Lets a recording go on while the screen is off or another app is in front. Android allows that only to an app
 * that shows a notification, which is also where the user can pause and stop.
 */
internal class RecordingService : Service() {
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val model = recorder
        if (model == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            STOP -> model.stopRecording()
            PAUSE_OR_RESUME -> model.togglePause()
            else -> show(model)
        }
        return START_NOT_STICKY
    }

    @SuppressLint("WakelockTimeout") // A recording has no time limit. onDestroy lets go.
    private fun show(model: CameraModel) {
        val sound = if (model.isAllowed(Manifest.permission.RECORD_AUDIO)) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        try {
            startForeground(1, notification(model), ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or sound)
        } catch (e: RuntimeException) {
            // Android refuses if the user left at this very moment. The recording then ends, and is saved.
            Log.w("RecordingService", "Cannot record in the background", e)
            stopSelf()
            return
        }
        if (awake == null) {
            awake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Darkloom:recording")
                .apply { acquire() }
        }
        model.keepRecordingWhenHidden()
    }

    private fun notification(model: CameraModel): Notification {
        // Not a silent one, because many phones hide those on the lock screen. It makes no sound all the same.
        val channel = NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_DEFAULT)
        channel.setSound(null, null)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)

        val paused = model.recordingState == RecordingState.PAUSED
        // The same intent as the app's icon, so that it returns to the open screen.
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it.setPackage(null), PendingIntent.FLAG_IMMUTABLE)
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.camera_recording)
            .setContentTitle(if (paused) "Recording paused" else "Recording video")
            .setContentText(model.problem)
            .setColor(getColor(android.R.color.holo_red_light))
            .setShowWhen(!paused)
            .setUsesChronometer(!paused)
            .setWhen(System.currentTimeMillis() - model.recordedNs / 1_000_000)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                if (paused) {
                    button(R.drawable.camera_resume, "Resume", PAUSE_OR_RESUME)
                } else {
                    button(R.drawable.camera_pause, "Pause", PAUSE_OR_RESUME)
                },
            )
            .addAction(button(R.drawable.camera_recording, "Stop", STOP))
            .build()
    }

    private fun button(icon: Int, label: String, action: String): Notification.Action {
        val intent = Intent(this, RecordingService::class.java).setAction(action)
        return Notification.Action.Builder(
            Icon.createWithResource(this, icon), label,
            PendingIntent.getService(this, 0, intent, PendingIntent.FLAG_IMMUTABLE),
        ).build()
    }

    override fun onDestroy() {
        awake?.release()
        awake = null
    }

    companion object {
        private const val CHANNEL = "recording"
        private const val STOP = "stop"
        private const val PAUSE_OR_RESUME = "pause_or_resume"

        @SuppressLint("StaticFieldLeak") // Only set while recording, which the camera must outlive anyway.
        private var recorder: CameraModel? = null

        /** Call it when a recording starts, while the app is on the screen, and when what the notification says changes. */
        fun show(context: Context, model: CameraModel) {
            recorder = model
            context.startService(Intent(context, RecordingService::class.java))
        }

        fun end(context: Context) {
            recorder = null
            context.stopService(Intent(context, RecordingService::class.java))
        }
    }
}
