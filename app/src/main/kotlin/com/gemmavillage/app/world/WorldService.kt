package com.gemmavillage.app.world

import android.annotation.SuppressLint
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
import com.gemmavillage.core.world.WorldKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps the hourly slot queue alive with the screen off. The notification shows only the world
 * clock and a Pause action while the world runs. The partial wake lock is held only while the
 * world runs and is released on pause, stop, or service destruction.
 */
class WorldService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var observing = false

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as GemmaVillageApp).container
        if (intent?.action == ACTION_PAUSE) {
            val requested = intent.getStringExtra(EXTRA_WORLD_KIND)?.let {
                runCatching { WorldKind.valueOf(it) }.getOrNull()
            }
            container.pauseWorldFromNotification(requested)
        }
        val state = container.serviceState.value
        showForeground(state.notificationText, state.paused, state.worldKind, state.running && !state.paused)
        if (state.running && !state.paused) acquireWake() else releaseWake()
        if (!observing) {
            observing = true
            scope.launch {
                if (!state.running) {
                    withContext(Dispatchers.IO) { container.restoreServiceWorlds() }
                }
                container.serviceState.collect { latest ->
                    if (!latest.running) {
                        stopSelfClean()
                    } else {
                        showForeground(
                            latest.notificationText,
                            latest.paused,
                            latest.worldKind,
                            !latest.paused,
                        )
                        if (latest.paused) releaseWake() else acquireWake()
                    }
                }
            }
        }
        return START_STICKY
    }

    private fun showForeground(clockText: String, paused: Boolean, worldKind: WorldKind?, canPause: Boolean) {
        val notification = buildNotification(clockText.ifBlank { "Gemma Village" }, paused, worldKind, canPause)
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

    private fun buildNotification(
        text: String,
        paused: Boolean,
        worldKind: WorldKind?,
        canPause: Boolean,
    ): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Gemma Village")
            .setContentText(if (paused) "Paused · $text" else text)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (canPause) {
            builder.addAction(
                NotificationCompat.Action.Builder(
                    android.R.drawable.ic_media_pause,
                    "Pause",
                    pauseIntent(worldKind),
                ).build(),
            )
        }
        return builder.build()
    }

    private fun pauseIntent(worldKind: WorldKind?): PendingIntent {
        val intent = Intent(this, WorldService::class.java)
            .setAction(ACTION_PAUSE)
            .putExtra(EXTRA_WORLD_KIND, worldKind?.name)
        return PendingIntent.getService(
            this,
            1,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL_ID, "World clock", NotificationManager.IMPORTANCE_LOW)
        channel.description = "Shows the world clock and Pause control while the simulation runs."
        channel.setShowBadge(false)
        manager.createNotificationChannel(channel)
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWake() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val lock = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GemmaVillage:world").apply {
            setReferenceCounted(false)
        }
        wakeLock = lock
        runCatching { lock.acquire() }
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
        private const val ACTION_PAUSE = "com.gemmavillage.app.action.PAUSE_WORLD"
        private const val EXTRA_WORLD_KIND = "world_kind"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, WorldService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WorldService::class.java))
        }
    }
}
