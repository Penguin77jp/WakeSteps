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
import android.os.SystemClock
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
private const val ACTION_SCANNED = "com.wakesteps.SCANNED"
private const val ACTION_REST = "com.wakesteps.REST"
private const val SCANNED_AT = "scanned_at"
private const val SESSION_ID = "session_id"
private const val FIRST_RING = "first_ring"
private const val TRACKING_CHANNEL = "wake_alarm"
private const val COMPLETE_CHANNEL = "wake_complete"
private const val TRACKING_ID = 1
private const val COMPLETE_ID = 2
private const val FADE_START = 0.1f
private const val FADE_MS = 18_000L

class WakeService : Service() {
    private lateinit var store: WakeStore
    private lateinit var notifications: NotificationManager
    private var player: MediaPlayer? = null
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var tracking: Job? = null
    private var fade: Job? = null
    /** 今の音を鳴らし始めたときの鳴動回数。回数が増えたら新しい上限で10%から上げ直す。 */
    private var fadeRings = 0
    /** いまのフェードで決まっている音量（下げる前）。 */
    private var baseVolume = FADE_START
    private var duckLoop: Job? = null
    private var ducked = false
    /** 前回の確認から歩数が増えた（歩いている）。 */
    @Volatile private var walking = false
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
        val ours = intent?.getLongExtra(SESSION_ID, 0) == session.id
        if (intent?.action == ACTION_SILENCE && ours) {
            store.silence()
            session = session.copy(ringing = false)
        }
        val health = canStartHealthService(this)
        promote(trackingNotification(session), health, session.ringing)
        if (intent?.action == ACTION_SCANNED && ours) {
            val at = intent.getLongExtra(SCANNED_AT, System.currentTimeMillis())
            finishWake(session.id, WakeMethod.QR, java.time.Instant.ofEpochMilli(at))
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_REST && ours) {
            if (RestRules.remaining(store.restDates, java.time.LocalDate.now()) > 0) {
                restToday(session.id)
                return START_NOT_STICKY
            }
        }

        if (session.fallback && session.steps >= session.goal) {
            val done = session
            tracking = scope.launch { finishFallback(done) }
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
        val startSteps = session.steps.toLong()
        tracking = scope.launch {
            var lastCount = startSteps
            while (isActive) {
                val active = store.session?.takeIf { it.id == id } ?: break
                // 通常はコードを読むまで終わらない。歩数は音量を下げる合図にだけ使う。切り替えたあとは、切り替えた時刻からの200歩で終わる。
                val since = if (active.fallback) active.fallbackAt else active.startedAt
                val count = withTimeoutOrNull(2_500) {
                    val connection = client ?: healthClient(this@WakeService)?.also { client = it }
                    connection?.stepsSince(since)
                }
                walking = count != null && count > lastCount
                if (count != null) lastCount = maxOf(lastCount, count)
                val steps = (count?.coerceAtLeast(active.steps.toLong()) ?: active.steps.toLong())
                    .coerceAtMost(if (active.fallback) active.goal.toLong() else 100_000L).toInt()
                if (active.fallback && steps >= active.goal) {
                    finishFallback(active)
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

    /** 代わりの歩数で終える。起床の時刻は、アプリが気づいた時刻ではなく、実際に歩数に達した時刻にする。 */
    private suspend fun finishFallback(session: WakeSession) {
        val from = java.time.Instant.ofEpochMilli(session.fallbackAt)
        val now = java.time.Instant.now()
        val perMinute = withTimeoutOrNull(2_500) {
            (client ?: healthClient(this@WakeService)?.also { client = it })?.stepsPerMinute(from, now)
        }
        finishWake(session.id, WakeMethod.FALLBACK, WakeMethod.fallbackReachedAt(from, perMinute, now), guardSince = now)
    }

    private fun finishWake(
        id: Long, method: String, reachedAt: java.time.Instant, guardSince: java.time.Instant = reachedAt
    ) {
        if (!store.end(id, reachedAt, method, guardSince)) return
        WakeSync.request(this)
        val schedule = AlarmSchedule(this)
        schedule.cancelReminder()
        // 起床が済んだ直後なので、直近の起床から30分は厳しく見る。
        val strict = SleepWatch.strictNow(store.outdoorPhase, guardSince)
        schedule.scheduleOutdoorCheck(
            guardSince.plus(java.time.Duration.ofMinutes(SleepWatch.checkMin(strict))), strict
        )
        MorningService.sync(this)
        WidgetUpdater.update(this)
        stopSound()
        stopForeground(STOP_FOREGROUND_REMOVE)
        // 終わったことは祝わない。音を止めて、静かな常駐通知（MorningService）と朝のTODOに引き継ぐ。
        notifications.cancel(COMPLETE_ID)
        if (getSystemService(PowerManager::class.java).isInteractive) MorningLauncher.tryShow(this)
        stopSelf()
    }

    /** 今日は休む：外歩きも二度寝の見守りも始めず、今日の再通知と確認をすべて片づける。 */
    private fun restToday(id: Long) {
        if (!store.endRest(id)) return
        val schedule = AlarmSchedule(this)
        schedule.cancelReminder()
        schedule.cancelOutdoorCheck()
        MorningFlow.end(this)
        WakeSync.request(this)
        WidgetUpdater.update(this)
        stopSound()
        stopForeground(STOP_FOREGROUND_REMOVE)
        notifications.cancel(COMPLETE_ID)
        stopSelf()
    }

    private fun ring() {
        // 回を重ねるごとに少しずつ強くする。最初から最大音量だとアプリが嫌われる。
        val rings = store.session?.let { store.records[it.date]?.ringCount } ?: 1
        val limit = limitFor(rings)
        // 鳴らし直したら、画面のスキャナーは閉じた状態に戻る。音量も下げない。
        if (rings != fadeRings) store.scannerAt = 0
        if (player != null || ringtone != null) {
            // 鳴りっぱなしで再通知が来たら、新しい上限で10%から上げ直す。
            if (rings != fadeRings) {
                if (rings >= 2 && vibrator == null) vibrate()
                startFade(rings, limit)
            }
            return
        }
        notifications.cancel(COMPLETE_ID)
        // 前日に尋ねたままの自己申告の通知は、次の朝のアラームが始まったら消す。
        notifications.cancel(SLEPT_NOTIFICATION)
        if (rings >= 2) vibrate()
        // 同期した「通常」の曲があればそれを。無い・鳴らせないときは設定の音、さらに標準の音。
        player = Music.play(this, MUSIC_NORMAL, store, alarmAudio(), FADE_START, ::onTrackError)
        if (player != null) startFade(rings, limit) else startDefaultSound(rings, limit)
    }

    private fun limitFor(rings: Int) = AlarmVolume.limitFor(rings)

    /** 本人がスキャナーを開いてから60秒と、歩いている間は音を20%に下げる。 */
    private fun isDucking() = walking || AlarmVolume.scannerDucked(store.scannerAt, System.currentTimeMillis())

    private fun applyVolume() {
        val volume = AlarmVolume.apply(baseVolume, ducked)
        player?.setVolume(volume, volume)
        if (Build.VERSION.SDK_INT >= 28) ringtone?.volume = volume
    }

    private fun startDuckWatch() {
        if (duckLoop?.isActive == true) return
        duckLoop = scope.launch {
            while (isActive) {
                val now = isDucking()
                if (now != ducked) {
                    ducked = now
                    applyVolume()
                }
                delay(1_000)
            }
        }
    }

    /** 曲の再生が途中で失敗したとき。無音にならないよう、設定の音か標準の音に切り替える。 */
    private fun onTrackError() {
        player?.release()
        player = null
        if (ringtone == null && store.session?.ringing == true) startDefaultSound(fadeRings, limitFor(fadeRings))
    }

    private fun startDefaultSound(rings: Int, limit: Float) {
        val sound = store.settings.soundUri
        if (sound != null && Build.VERSION.SDK_INT >= 28) {
            val selected = try {
                RingtoneManager.getRingtone(this, Uri.parse(sound))?.apply {
                    audioAttributes = alarmAudio()
                    isLooping = true
                    this.volume = FADE_START
                    play()
                }
            } catch (_: SecurityException) {
                null
            }
            if (selected?.isPlaying == true) {
                ringtone = selected
                startFade(rings, limit)
                return
            }
            selected?.stop()
        }
        player = MediaPlayer.create(this, R.raw.wake_alarm, alarmAudio(), 0)?.apply {
            setWakeMode(this@WakeService, PowerManager.PARTIAL_WAKE_LOCK)
            isLooping = true
            setVolume(FADE_START, FADE_START)
            start()
        }
        startFade(rings, limit)
    }

    /** 音量を 10% から [limit] まで18秒で滑らかに上げる。突然の大音量で驚かないように。 */
    private fun startFade(rings: Int, limit: Float) {
        fade?.cancel()
        fadeRings = rings
        startDuckWatch()
        fade = scope.launch {
            val started = SystemClock.elapsedRealtime()
            while (isActive) {
                val elapsed = SystemClock.elapsedRealtime() - started
                baseVolume = fadeVolume(elapsed, FADE_MS, FADE_START, limit)
                applyVolume()
                if (elapsed >= FADE_MS) break
                delay(200)
            }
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
        fade?.cancel()
        fade = null
        duckLoop?.cancel()
        duckLoop = null
        ducked = false
        store.scannerAt = 0
        baseVolume = FADE_START
        fadeRings = 0
        ringtone?.stop()
        ringtone = null
        vibrator?.cancel()
        vibrator = null
        player?.release()
        player = null
    }

    private fun trackingNotification(session: WakeSession, canRead: Boolean = true): Notification {
        val remaining = session.goal - session.steps
        val late = pastSuccessDeadline(
            session.date, session.scheduledWake, java.time.ZoneId.systemDefault(), java.time.Instant.now()
        )
        val lateHint = Coach.lateText(if (session.fallback) remaining else null)
        val title = when {
            late -> lateHint.first
            session.ringing -> "起床アラーム"
            session.fallback -> "起床まであと ${remaining} 歩"
            else -> Coach.ALARM_SCAN_TITLE
        }
        val builder = Notification.Builder(this, TRACKING_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(
                if (!canRead) "Health Connect の歩数とバックグラウンド読み取りの許可を確認してください。"
                else if (late) lateHint.second
                else if (session.fallback) "残り ${remaining} 歩（${session.steps} / ${session.goal} 歩）"
                else Coach.ALARM_SCAN_HINT
            )
            .apply { if (session.fallback) setProgress(session.goal, session.steps, false) }
            .setContentIntent(alarmScreen())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_ALARM)
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        if (session.ringing) builder.setFullScreenIntent(alarmScreen(), true)
        if (Build.VERSION.SDK_INT >= 36 && session.fallback) {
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
        notifications.deleteNotificationChannel(COMPLETE_CHANNEL)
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

        /** 玄関のコードを読んだ。読んだ時刻が起床の時刻になる。 */
        fun scanned(context: Context, id: Long, at: Long) {
            context.startForegroundService(command(context, ACTION_SCANNED, id).putExtra(SCANNED_AT, at))
        }

        /** 今日は休む。週の回数の確認は受け取った側でもう一度行う。 */
        fun rest(context: Context, id: Long) {
            context.startForegroundService(command(context, ACTION_REST, id))
        }

        private fun command(context: Context, action: String, id: Long) =
            Intent(context, WakeService::class.java).setAction(action).putExtra(SESSION_ID, id)
    }
}
