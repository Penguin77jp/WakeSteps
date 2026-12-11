package com.wakesteps

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.health.connect.client.HealthConnectClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val ACTION_REFRESH = "com.wakesteps.REFRESH"
private const val ACTION_SILENCE = "com.wakesteps.SILENCE"
private const val SESSION_ID = "session_id"
private const val FIRST_RING = "first_ring"
private const val TRACKING_CHANNEL = "wake_alarm"
private const val COMPLETE_CHANNEL = "wake_complete"
private const val TRACKING_ID = 1
private const val COMPLETE_ID = 2

class WakeService : Service() {
    private lateinit var store: WakeStore
    private lateinit var notifications: NotificationManager
    private var player: MediaPlayer? = null
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var tracking: Job? = null
    private var client: HealthConnectClient? = null

    override fun onCreate() {
        super.onCreate()
        store = WakeStore(this)
        notifications = getSystemService(NotificationManager::class.java)
        createChannels()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        tracking?.cancel()
        var session = store.session
        if (session == null) {
            // A notification action can arrive just after the session has ended.
            promote(Notification.Builder(this, TRACKING_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification).build(), health = false, ringing = true)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_SILENCE && intent.getLongExtra(SESSION_ID, 0) == session.id) {
            store.silence()
            session = session.copy(ringing = false)
        }

        val health = canStartHealthService(this)
        promote(trackingNotification(session), health, session.ringing)
        if (session.steps >= session.goal) {
            finishWake(session.id)
            return START_NOT_STICKY
        }
        if (!session.ringing) {
            stopSound()
            if (!health) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val firstRing = intent?.getBooleanExtra(FIRST_RING, false) == true
        if (firstRing && session.ringing) ring()
        val id = session.id
        tracking = scope.launch {
            while (isActive) {
                val active = store.session?.takeIf { it.id == id } ?: break
                val count = withTimeoutOrNull(2_500) {
                    val connection = client ?: healthClient(this@WakeService)?.also { client = it }
                    connection?.stepsSince(active.startedAt)
                }
                val steps = count?.coerceIn(active.steps.toLong(), active.goal.toLong())?.toInt()
                    ?: active.steps
                if (steps >= active.goal) {
                    finishWake(id)
                    break
                }
                if (steps != active.steps) store.count(steps)
                if (active.ringing) ring()
                val updated = active.copy(steps = steps)
                notifications.notify(TRACKING_ID, trackingNotification(updated, count != null))
                delay(20_000)
            }
        }
        return START_STICKY
    }

    private fun promote(notification: Notification, health: Boolean, ringing: Boolean) {
        if (Build.VERSION.SDK_INT >= 34) {
            val healthType = if (health) ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH else 0
            val media = if (ringing || !health) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
            startForeground(TRACKING_ID, notification, healthType or media)
        } else {
            startForeground(TRACKING_ID, notification)
        }
    }

    private fun finishWake(id: Long) {
        val reachedAt = java.time.Instant.now()
        if (!store.end(id, reachedAt)) return
        WakeSync.request(this)
        val schedule = AlarmSchedule(this)
        schedule.cancelReminder()
        schedule.scheduleOutdoorCheck(reachedAt.plus(java.time.Duration.ofMinutes(5)))
        stopSound()
        stopForeground(STOP_FOREGROUND_REMOVE)
        val (title, text) = Coach.wakeText(store.settings.outdoorMin)
        notifications.notify(
            COMPLETE_ID,
            Notification.Builder(this, COMPLETE_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(openApp(this))
                .setAutoCancel(true)
                .build()
        )
        stopSelf()
    }

    private fun ring() {
        if (player != null || ringtone != null) return
        notifications.cancel(COMPLETE_ID)
        // 回を重ねるごとに少しずつ強くする。最初から最大音量だとアプリが嫌われる。
        val rings = store.session?.let { store.records[it.date]?.ringCount } ?: 1
        val volume = (0.4f + 0.2f * (rings - 1)).coerceAtMost(1f)
        if (rings >= 2) vibrate()
        val sound = store.settings.soundUri
        if (sound != null && Build.VERSION.SDK_INT >= 28) {
            val selected = try {
                RingtoneManager.getRingtone(this, Uri.parse(sound))?.apply {
                    audioAttributes = alarmAudio()
                    isLooping = true
                    this.volume = volume
                    play()
                }
            } catch (_: SecurityException) {
                null
            }
            if (selected?.isPlaying == true) {
                ringtone = selected
                return
            }
            selected?.stop()
        }
        player = MediaPlayer.create(this, R.raw.wake_alarm, alarmAudio(), 0)?.apply {
            setWakeMode(this@WakeService, PowerManager.PARTIAL_WAKE_LOCK)
            isLooping = true
            setVolume(volume, volume)
            start()
        }
    }

    private fun vibrate() {
        val device = if (Build.VERSION.SDK_INT >= 31) {
            getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION") getSystemService(Vibrator::class.java)
        }
        if (!device.hasVibrator()) return
        vibrator = device
        device.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 700), 0), alarmAudio())
    }

    private fun stopSound() {
        ringtone?.stop()
        ringtone = null
        vibrator?.cancel()
        vibrator = null
        player?.release()
        player = null
    }

    private fun trackingNotification(session: WakeSession, canRead: Boolean = true): Notification {
        val remaining = session.goal - session.steps
        val late = System.currentTimeMillis() > session.date.atTime(session.scheduledWake)
            .atZone(java.time.ZoneId.systemDefault()).plusMinutes(30).toInstant().toEpochMilli()
        val title = when {
            late -> Coach.lateText(remaining).first
            session.ringing -> "起床アラーム"
            else -> "起床まであと ${remaining} 歩"
        }
        val builder = Notification.Builder(this, TRACKING_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(
                if (!canRead) "Health Connect の歩数とバックグラウンド読み取りの許可を確認してください。"
                else if (late) Coach.lateText(remaining).second
                else "残り ${remaining} 歩（${session.steps} / ${session.goal} 歩）"
            )
            .setProgress(session.goal, session.steps, false)
            .setContentIntent(alarmScreen())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_ALARM)
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        if (session.ringing) builder.setFullScreenIntent(alarmScreen(), true)
        if (Build.VERSION.SDK_INT >= 36) {
            // Android 16: ロック画面とステータスバーに残り歩数を出し続ける（Live Updates）。
            builder.setStyle(
                Notification.ProgressStyle()
                    .setProgressSegments(listOf(Notification.ProgressStyle.Segment(session.goal).setColor(0xFFFF9F45.toInt())))
                    .setProgress(session.steps)
            )
            builder.setShortCriticalText("あと${remaining}歩")
            builder.setFlag(Notification.FLAG_PROMOTED_ONGOING, true)
        }
        if (session.ringing) {
            val mute = PendingIntent.getForegroundService(
                this, 0, command(this, ACTION_SILENCE, session.id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(Notification.Action.Builder(null, "音を止める", mute).build())
        }
        return builder.build()
    }

    private fun alarmScreen(): PendingIntent = PendingIntent.getActivity(
        this, 1, Intent(this, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun createChannels() {
        notifications.createNotificationChannel(
            NotificationChannel(TRACKING_CHANNEL, "アラーム・歩数計測", NotificationManager.IMPORTANCE_HIGH)
                .apply { setSound(null, null) }
        )
        val soundName = resources.getResourceEntryName(R.raw.wake_chime)
        val chime = Uri.parse("android.resource://$packageName/raw/$soundName")
        notifications.createNotificationChannel(
            NotificationChannel(COMPLETE_CHANNEL, "起床達成", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(chime, alarmAudio())
            }
        )
    }

    private fun alarmAudio() = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    override fun onDestroy() {
        scope.cancel()
        stopSound()
        super.onDestroy()
    }

    companion object {
        fun refresh(context: Context, id: Long, firstRing: Boolean = false) {
            context.startForegroundService(command(context, ACTION_REFRESH, id).putExtra(FIRST_RING, firstRing))
        }

        fun silence(context: Context, id: Long) {
            context.startForegroundService(command(context, ACTION_SILENCE, id))
        }

        private fun command(context: Context, action: String, id: Long) =
            Intent(context, WakeService::class.java).setAction(action).putExtra(SESSION_ID, id)
    }
}
