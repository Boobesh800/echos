package com.example.voice

import android.Manifest
import android.app.AlarmManager
import android.app.ForegroundServiceStartNotAllowedException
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
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.EchoVaultApp
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class VoiceAssistantService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateObserverJob: Job? = null
    private var wakeLockRenewalJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var lastWakeLockRefreshElapsedMs = 0L

    private val orchestrator: VoiceAssistantOrchestrator
        get() = (application as EchoVaultApp).orchestrator

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                orchestrator.onServiceStopped()
                wakeLockRenewalJob?.cancel()
                cancelHeartbeatAlarm()
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                orchestrator.pauseListening()
                cancelHeartbeatAlarm()
                updateNotification("Paused • Tap Resume to listen offline", isPaused = true)
                return START_STICKY
            }
            ACTION_RESUME -> {
                acquireWakeLock(forceRefresh = true)
                scheduleNextHeartbeatAlarm()
                orchestrator.startVoiceTurn()
                return START_STICKY
            }
            ACTION_HEARTBEAT -> {
                if (!promoteToForeground()) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (orchestrator.isBackgroundServiceActive.value && !orchestrator.isPausedInBackground.value) {
                    acquireWakeLock(forceRefresh = true)
                    scheduleNextHeartbeatAlarm()
                    orchestrator.onServiceHeartbeat()
                }
                return START_STICKY
            }
            else -> {
                if (!promoteToForeground()) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                startWakeLockRenewalLoop()
                scheduleNextHeartbeatAlarm()
                orchestrator.onServiceStarted()
                observePipelineForNotification()
                return START_STICKY
            }
        }
    }

    private fun promoteToForeground(): Boolean {
        val micGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!micGranted) {
            return false
        }

        val notification = buildNotification("Listening offline • Screen-off & other apps ready", isPaused = false)
        return try {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            true
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is ForegroundServiceStartNotAllowedException
            ) {
                false
            } else {
                false
            }
        }
    }

    private fun observePipelineForNotification() {
        stateObserverJob?.cancel()
        stateObserverJob = serviceScope.launch {
            orchestrator.pipelineState.collectLatest { state ->
                val isPaused = orchestrator.isPausedInBackground.value
                val text = when (state) {
                    is AssistantPipelineState.Listening -> {
                        if (state.partialTranscript.isBlank()) {
                            "Listening offline • Screen-off & other apps active"
                        } else {
                            "Heard: \"${state.partialTranscript.take(48)}\""
                        }
                    }
                    is AssistantPipelineState.Thinking -> "Thinking on-device…"
                    is AssistantPipelineState.Speaking -> "Speaking offline reply…"
                    is AssistantPipelineState.Error -> state.message.take(64)
                    AssistantPipelineState.Idle -> {
                        if (isPaused) "Paused • Tap Resume" else "Standing by offline"
                    }
                }
                updateNotification(text, isPaused = isPaused)
            }
        }
    }

    private fun startWakeLockRenewalLoop() {
        acquireWakeLock(forceRefresh = true)
        wakeLockRenewalJob?.cancel()
        wakeLockRenewalJob = serviceScope.launch(Dispatchers.Default) {
            while (isActive) {
                delay(HEARTBEAT_POLL_MS)
                if (orchestrator.isBackgroundServiceActive.value && !orchestrator.isPausedInBackground.value) {
                    val elapsed = SystemClock.elapsedRealtime() - lastWakeLockRefreshElapsedMs
                    if (elapsed >= WAKELOCK_REFRESH_INTERVAL_MS || wakeLock?.isHeld != true) {
                        acquireWakeLock(forceRefresh = true)
                        scheduleNextHeartbeatAlarm()
                    }
                    orchestrator.onServiceHeartbeat()
                }
            }
        }
    }

    private fun scheduleNextHeartbeatAlarm() {
        try {
            val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val triggerAt = SystemClock.elapsedRealtime() + WAKELOCK_REFRESH_INTERVAL_MS
            val pendingIntent = buildHeartbeatPendingIntent()
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                triggerAt,
                pendingIntent
            )
        } catch (_: Throwable) {
        }
    }

    private fun cancelHeartbeatAlarm() {
        try {
            val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarmManager.cancel(buildHeartbeatPendingIntent())
        } catch (_: Throwable) {
        }
    }

    private fun buildHeartbeatPendingIntent(): PendingIntent {
        val intent = Intent(this, VoiceAssistantService::class.java).apply {
            action = ACTION_HEARTBEAT
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(
                this,
                19,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else {
            PendingIntent.getService(
                this,
                19,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }

    private fun updateNotification(statusText: String, isPaused: Boolean) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(statusText, isPaused))
    }

    private fun buildNotification(statusText: String, isPaused: Boolean): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleIntent = PendingIntent.getService(
            this,
            11,
            Intent(this, VoiceAssistantService::class.java).apply {
                action = if (isPaused) ACTION_RESUME else ACTION_PAUSE
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            12,
            Intent(this, VoiceAssistantService::class.java).apply {
                action = ACTION_STOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("EchoVault Offline Voice")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openAppIntent)
            .addAction(
                0,
                getString(if (isPaused) R.string.action_resume else R.string.action_pause),
                toggleIntent
            )
            .addAction(0, getString(R.string.action_stop), stopIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun acquireWakeLock(forceRefresh: Boolean = false) {
        if (wakeLock?.isHeld == true && !forceRefresh) return
        if (forceRefresh) releaseWakeLock()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "EchoVault::OfflineVoiceWakeLock"
        ).apply {
            setReferenceCounted(false)
            acquire(WAKELOCK_HOLD_MS)
        }
        lastWakeLockRefreshElapsedMs = SystemClock.elapsedRealtime()
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Throwable) {
        }
        wakeLock = null
    }

    override fun onDestroy() {
        stateObserverJob?.cancel()
        wakeLockRenewalJob?.cancel()
        cancelHeartbeatAlarm()
        serviceScope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.example.voice.ACTION_START"
        const val ACTION_STOP = "com.example.voice.ACTION_STOP"
        const val ACTION_PAUSE = "com.example.voice.ACTION_PAUSE"
        const val ACTION_RESUME = "com.example.voice.ACTION_RESUME"
        const val ACTION_HEARTBEAT = "com.example.voice.ACTION_HEARTBEAT"
        private const val CHANNEL_ID = "echovault_offline_voice"
        private const val NOTIFICATION_ID = 4041
        private const val HEARTBEAT_POLL_MS = 60_000L
        private const val WAKELOCK_REFRESH_INTERVAL_MS = 15 * 60 * 1000L
        private const val WAKELOCK_HOLD_MS = 45 * 60 * 1000L
    }
}
