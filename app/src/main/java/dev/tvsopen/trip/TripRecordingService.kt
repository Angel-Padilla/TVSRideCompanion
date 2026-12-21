package dev.tvsopen.trip

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.tvsopen.log.Log
import dev.tvsopen.ui.MainActivity

/**
 * Foreground service that keeps camera capture and telemetry recording alive
 * while the rider switches to navigation, leaves the app in the background, or
 * dims the screen with the in-app battery saver.
 */
class TripRecordingService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(
                statusText = intent.getStringExtra(EXTRA_STATUS_TEXT) ?: DEFAULT_STATUS,
                withAudio = intent.getBooleanExtra(EXTRA_WITH_AUDIO, false),
                withGps = intent.getBooleanExtra(EXTRA_WITH_GPS, false),
                withCamera = intent.getBooleanExtra(EXTRA_WITH_CAMERA, true),
            )
            ACTION_STOP_RECORDING -> {
                Log.i(TAG, "stop requested from notification")
                TripCaptureController.stopActive()
                if (!TripCaptureController.isBusy) {
                    stopSelf()
                }
            }
            else -> stopSelf()
        }
        // Never restart from background after process death: Android 14 forbids
        // starting a camera foreground service without a visible activity, and
        // TripStore.recoverInterrupted() handles any unfinished clip cleanly.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun handleStart(statusText: String, withAudio: Boolean, withGps: Boolean, withCamera: Boolean) {
        if (withCamera && !hasPermission(this, Manifest.permission.CAMERA)) {
            Log.w(TAG, "cannot start trip foreground service: CAMERA not granted")
            stopSelf()
        } else if (enterForegroundTyped(statusText, withAudio, withGps, withCamera)) {
            running = true
            acquireWakeLock()
        } else {
            stopSelf()
        }
    }

    private fun enterForegroundTyped(
        statusText: String,
        withAudio: Boolean,
        withGps: Boolean,
        withCamera: Boolean,
    ): Boolean {
        val notification = buildNotification(this, statusText, withCamera)
        activeWithCamera = withCamera
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (withCamera) {
                val includeMic = withAudio && hasPermission(this, Manifest.permission.RECORD_AUDIO)
                val includeLocation = withGps && hasLocationPermission(this)
                var desiredType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                if (includeMic) desiredType = desiredType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                if (includeLocation) desiredType = desiredType or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                startTypedApi30(notification, desiredType, fallbackCameraOnly = includeMic || includeLocation)
            } else {
                startLogOnlyTypedApi30(notification, withGps)
            }
        } else {
            runCatching {
                startForeground(NOTIF_ID, notification)
                true
            }.getOrElse { e ->
                Log.e(TAG, "startForeground failed: ${e.message}")
                false
            }
        }
    }

    private fun startLogOnlyTypedApi30(notification: Notification, withGps: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val includeLocation = withGps && hasLocationPermission(this)
        val includeConnected = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            hasPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
        var desiredType = 0
        if (includeLocation) desiredType = desiredType or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        if (includeConnected) desiredType = desiredType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (desiredType == 0 && hasPermission(this, Manifest.permission.CAMERA)) {
            desiredType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        return if (desiredType == 0) {
            Log.w(TAG, "cannot start log-only foreground service: no location/BLE/camera permission granted")
            false
        } else {
            try {
                startForeground(NOTIF_ID, notification, desiredType)
                true
            } catch (e: SecurityException) {
                Log.w(TAG, "log-only typed startForeground refused: ${e.message}")
                false
            }
        }
    }

    private fun startTypedApi30(
        notification: Notification,
        desiredType: Int,
        fallbackCameraOnly: Boolean,
    ): Boolean {
        return if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            false
        } else {
            try {
                startForeground(NOTIF_ID, notification, desiredType)
                true
            } catch (e: SecurityException) {
                Log.w(TAG, "typed camera/mic startForeground refused: ${e.message}")
                retryCameraOnlyApi30(notification, fallbackCameraOnly)
            }
        }
    }

    private fun retryCameraOnlyApi30(notification: Notification, enabled: Boolean): Boolean =
        if (!enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            false
        } else {
            try {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
                true
            } catch (e: SecurityException) {
                Log.e(TAG, "camera-only startForeground refused: ${e.message}")
                false
            }
        }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG).apply {
            setReferenceCounted(false)
            acquire(MAX_WAKE_LOCK_MS)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
    }

    companion object {
        private const val TAG = "TripRecordSvc"
        private const val WAKE_TAG = "TVSRide:tripCapture"
        private const val CHANNEL = "trip_recording"
        private const val NOTIF_ID = 2
        private const val STOP_REQUEST_CODE = 2
        private const val DEFAULT_STATUS = "Recording trip…"
        private const val MAX_WAKE_LOCK_MS = 4L * 60L * 60L * 1_000L

        const val ACTION_START = "dev.tvsopen.trip.START_RECORDING_SERVICE"
        const val ACTION_STOP_RECORDING = "dev.tvsopen.trip.STOP_RECORDING"
        private const val EXTRA_WITH_AUDIO = "with_audio"
        private const val EXTRA_WITH_GPS = "with_gps"
        private const val EXTRA_WITH_CAMERA = "with_camera"
        private const val EXTRA_STATUS_TEXT = "status_text"

        @Volatile
        private var running: Boolean = false

        @Volatile
        private var activeWithCamera: Boolean = true

        fun start(
            context: Context,
            withAudio: Boolean,
            statusText: String,
            withGps: Boolean = false,
            withCamera: Boolean = true,
        ) {
            val app = context.applicationContext
            if (withCamera && !hasPermission(app, Manifest.permission.CAMERA)) return
            val intent = Intent(app, TripRecordingService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_WITH_AUDIO, withAudio)
                .putExtra(EXTRA_WITH_GPS, withGps)
                .putExtra(EXTRA_WITH_CAMERA, withCamera)
                .putExtra(EXTRA_STATUS_TEXT, statusText)
            runCatching { ContextCompat.startForegroundService(app, intent) }
                .onFailure { Log.w(TAG, "could not start foreground service: ${it.message}") }
        }

        fun updateNotification(context: Context, statusText: String) {
            if (!running) return
            val app = context.applicationContext
            val nm = app.getSystemService(NotificationManager::class.java) ?: return
            nm.notify(NOTIF_ID, buildNotification(app, statusText, activeWithCamera))
        }

        fun stop(context: Context) {
            running = false
            val app = context.applicationContext
            runCatching { app.stopService(Intent(app, TripRecordingService::class.java)) }
        }

        private fun hasPermission(context: Context, permission: String): Boolean =
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

        private fun hasLocationPermission(context: Context): Boolean =
            hasPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ||
                hasPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)

        private fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "Trip recording", NotificationManager.IMPORTANCE_LOW),
                )
            }
        }

        private fun buildNotification(
            context: Context,
            statusText: String,
            withCamera: Boolean = true,
        ): Notification {
            // Create the channel before building so startForeground never hits a missing channel.
            ensureChannel(context)
            val openApp = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val stopRecording = PendingIntent.getService(
                context,
                STOP_REQUEST_CODE,
                Intent(context, TripRecordingService::class.java).setAction(ACTION_STOP_RECORDING),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return NotificationCompat.Builder(context, CHANNEL)
                .setContentTitle(if (withCamera) "Recording trip" else "Logging trip telemetry")
                .setContentText(statusText)
                .setSmallIcon(if (withCamera) android.R.drawable.ic_menu_camera else android.R.drawable.ic_menu_compass)
                .setContentIntent(openApp)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .addAction(0, "Stop", stopRecording)
                .build()
        }
    }
}
