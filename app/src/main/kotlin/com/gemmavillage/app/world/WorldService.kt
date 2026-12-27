package com.gemmavillage.app.world

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.gemmavillage.app.GemmaVillageApp
import com.gemmavillage.app.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the hourly slot queue alive with the screen off. The notification shows only the world
 * clock. The partial wake lock is held only while the world runs and is released on pause.
 */
class WorldService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val container = (application as GemmaVillageApp).container
        scope.launch {
            container.serviceState.collect { state ->
                if (!state.running) {
                    stopSelfClean()
                } else {
                    showForeground(state.notificationText)
                    if (state.paused) releaseWake() else acquireWake()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as GemmaVillageApp).container
        val state = container.serviceState.value
        showForeground(state.notificationText)
        if (state.running && !state.paused) acquireWake() else releaseWake()
        return START_STICKY
    }

    private fun showForeground(clockText: String) {
        val notification = buildNotification(clockText.ifBlank { "Gemma Village" })
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun stopSelfClean() {
        releaseWake()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Gemma Village")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL_ID, "World clock", NotificationManager.IMPORTANCE_LOW)
        channel.description = "Shows the world day and hour while the simulation runs."
        channel.setShowBadge(false)
        manager.createNotificationChannel(channel)
    }

    private fun acquireWake() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val lock = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GemmaVillage:world").apply {
            setReferenceCounted(false)
        }
        wakeLock = lock
        runCatching { lock.acquire(12L * 60L * 60L * 1000L) }
    }

    private fun releaseWake() {
        val lock = wakeLock
        if (lock != null && lock.isHeld) runCatching { lock.release() }
    }

    override fun onDestroy() {
        releaseWake()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "village_world"
        private const val NOTIFICATION_ID = 4101

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, WorldService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WorldService::class.java))
        }
    }
}
