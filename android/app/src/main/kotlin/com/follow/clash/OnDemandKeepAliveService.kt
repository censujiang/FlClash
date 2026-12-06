package com.follow.clash

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.follow.clash.common.GlobalState
import com.follow.clash.common.ensureNotificationChannel

/**
 * Raises the priority of the app process while the existing Flutter network
 * watcher is needed. It does not create a tunnel, start the Core, or poll.
 */
class OnDemandKeepAliveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startPending = false
        // A stop may race the queued start. Promote first to satisfy Android's
        // foreground-service deadline, then immediately stop if no longer needed.
        val text = requestedText ?: intent?.getStringExtra(EXTRA_TEXT)
        if (text == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        runCatching { showNotification(text) }
            .onSuccess {
                if (requestedText == null) {
                    stopSelf(startId)
                } else {
                    instance = this
                }
            }
            .onFailure {
                GlobalState.log("Unable to promote on-demand monitor: $it")
                stopSelf(startId)
            }
        // A restarted service alone cannot restore the Flutter run intent.
        return START_NOT_STICKY
    }

    private fun showNotification(text: String) {
        ensureNotificationChannel()
        val openApp = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(this, GlobalState.NOTIFICATION_CHANNEL)
            .setSmallIcon(com.follow.clash.service.R.drawable.ic_service)
            .setContentTitle(applicationInfo.loadLabel(packageManager))
            .setContentText(text)
            .setContentIntent(openApp)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    @Suppress("DEPRECATION")
    override fun onDestroy() {
        if (instance === this) instance = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            stopForeground(true)
        }
        super.onDestroy()
    }

    companion object {
        // Separate from the VPN's notification ID; stopping the VPN must not
        // remove the monitor notification (or vice versa).
        private const val NOTIFICATION_ID = 3164
        private const val EXTRA_TEXT = "notification_text"
        private var requestedText: String? = null
        private var startPending = false
        private var instance: OnDemandKeepAliveService? = null

        // All calls come from the Flutter platform thread, like service callbacks.
        internal fun update(text: String?): Result<Unit> = runCatching {
            val previous = requestedText
            requestedText = text
            if (text == null) {
                instance?.stopSelf()
                instance = null
                return@runCatching
            }
            instance?.let {
                if (previous != text) it.showNotification(text)
                return@runCatching
            }
            if (!startPending) {
                val context = GlobalState.application
                val intent = Intent(context, OnDemandKeepAliveService::class.java)
                    .putExtra(EXTRA_TEXT, text)
                ContextCompat.startForegroundService(context, intent)
                startPending = true
            }
        }
    }
}
