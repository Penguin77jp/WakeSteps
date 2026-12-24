package com.wakesteps

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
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
import android.provider.Settings
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import kotlinx.coroutines.CompletableDeferred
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
private const val ACTION_ACTIVE = "com.wakesteps.ACTIVE"
private const val ACTION_DUE = "com.wakesteps.DUE"
private const val ACTION_SOON_CHECK = "com.wakesteps.SOON_CHECK"
private const val SCANNED_AT = "scanned_at"
private const val SESSION_ID = "session_id"
private const val FIRST_RING = "first_ring"
private const val TRACKING_CHANNEL = "wake_alarm"
private const val COMPLETE_CHANNEL = "wake_complete"
private const val TRACKING_ID = 1
private const val COMPLETE_ID = 2
private const val FADE_START = 0.1f
private const val FADE_MS = 18_000L
/** 歩数センサーの値を待つ長さ。 */
private const val COUNT_WAIT_MS = 3_000L
/** 最後の1歩から、歩いているとみなして音を下げておく長さ。 */
private const val STEPPING_MS = 8_000L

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
    private var fadeLimit = AlarmVolume.limitFor(1)
    /** いまのフェードで決まっている音量（下げる前）。 */
    private var baseVolume = FADE_START
    private var duckLoop: Job? = null
    private var ducked = false
    /** 前回の確認から歩数が増えた（歩いている）。 */
    @Volatile private var walking = false
    private var client: HealthConnectClient? = null

    /** 鳴らす直前と1分前に、歩数を確かめる仕事。 */
    private var check: Job? = null
    private val sensors by lazy { getSystemService(SensorManager::class.java) }
    private var counting = false
    private var lastTotal = 0L
    private var lastStepAt = 0L
    /** 歩数センサーの値が届くのを待っている相手。 */
    private var stepSeen: CompletableDeferred<Unit>? = null
    private val stepListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) = onSteps(event.values[0].toLong())
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }
    /** 支度中に画面が点いたら、朝のTODOを出す。 */
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) MorningLauncher.shownThisScreenOn = false
            else MorningLauncher.tryShow(context)
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = WakeStore(this)
        notifications = getSystemService(NotificationManager::class.java)
        createChannels()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        // USER_PRESENT は別の uid が送るので、NOT_EXPORTED では届かない。どれも保護されたブロードキャスト。
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screen, filter, RECEIVER_EXPORTED)
        else registerReceiver(screen, filter)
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
            if (mustWalk(this, session)) {
                // 支度の時間を過ぎたら、音は止めずに60秒だけ小さくする。
                store.scannerAt = System.currentTimeMillis()
            } else {
                store.silence()
                session = session.copy(ringing = false)
            }
        }
        val health = canStartHealthService(this)
        val counts = watchSteps()
        val due = intent?.action == ACTION_DUE && ours && !session.ringing
        // 歩数を確かめられないときは、待たずに鳴らす。
        val alert = due && !counts && store.ringAgain(session.id)
        if (alert) session = store.session ?: session
        promote(trackingNotification(session, alert = alert && !canOpenAlarm()), health, session.ringing)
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

        if (intent?.action == ACTION_ACTIVE && ours && !mustWalk(this, session)) {
            markActive(session.id)
            session = store.session ?: session
        }
        if (!session.ringing && (due || (intent?.action == ACTION_SOON_CHECK && ours))) {
            val id = session.id
            check?.cancel()
            check = scope.launch { if (due) ringUnlessActive(id) else warnUnlessActive(id) }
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
        if (alert) startRinging(session)
        track(session)
        return START_STICKY
    }

    private fun track(session: WakeSession) {
        val id = session.id
        tracking?.cancel()
        tracking = scope.launch {
            var lastCount: Long? = null
            var round = 0
            while (isActive) {
                val active = store.session?.takeIf { it.id == id } ?: break
                // 通常はコードを読むまで終わらない。歩数は音量を下げる合図にだけ使う。切り替えたあとは、切り替えた時刻から3分続けて歩くと終わる。
                val count = withTimeoutOrNull(2_500) { health()?.stepsSince(active.startedAt) }
                val perMinute = if (active.fallback) minutesSince(java.time.Instant.ofEpochMilli(active.fallbackAt)) else null
                // 歩数を読んでいる間に、活動で静かになったり、代わりの方法に切り替わったりしていることがある。
                val latest = store.session?.takeIf { it.id == id } ?: break
                val ringing = latest.ringing
                walking = count != null && lastCount.let { it != null && count > it }
                if (count != null) lastCount = maxOf(lastCount ?: 0, count)
                val steps = when {
                    latest.fallbackAt != active.fallbackAt -> latest.steps
                    active.fallback -> perMinute?.let(OutdoorWalk::progress) ?: active.steps
                    else -> (count ?: 0).coerceIn(active.steps.toLong(), 100_000L).toInt()
                }
                if (latest.fallback && steps >= latest.goal) {
                    finishFallback(latest)
                    break
                }
                if (steps != latest.steps) store.count(steps)
                if (ringing) ring()
                val updated = (store.session ?: break).copy(steps = steps)
                notifications.notify(TRACKING_ID, trackingNotification(updated, count != null))
                // コードを読まずに外へ出たとき。1分おきに見る。
                if (round++ % 3 == 2) checkWalk(id)
                delay(20_000)
            }
        }
    }

    /** 歩数センサーを読み始める。[again] なら登録し直して、今の値をすぐ受け取る。使えないときは false。 */
    private fun watchSteps(again: Boolean = false): Boolean {
        if (!canStartHealthService(this)) return false
        if (counting && !again) return true
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return false
        if (counting) sensors.unregisterListener(stepListener)
        counting = sensors.registerListener(stepListener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        return counting
    }

    /** 歩数センサーの値が届いた。[total] は端末の起動からの累計。 */
    private fun onSteps(total: Long) {
        if (lastTotal in 1 until total) lastStepAt = SystemClock.elapsedRealtime()
        lastTotal = total
        store.session?.let { session ->
            val before = store.paceBase
            val count = Pace.count(before, total)
            if (count.base != before) store.paceBase = count.base
            // 支度の時間を過ぎたら、20歩では静かにしない。続けて歩いたかは checkWalk が見る。
            if (count.active && !mustWalk(this, session)) markActive(session.id)
        }
        stepSeen?.complete(Unit)
    }

    /** 活動があった。音を止め、次に鳴る時刻をその時刻 [at] から数え直す。 */
    private fun markActive(id: Long, at: Long = System.currentTimeMillis()) {
        val before = store.session ?: return
        if (!store.markActive(id, at)) return
        val session = store.session ?: return
        val next = at + session.interval * 60_000L - System.currentTimeMillis()
        AlarmSchedule(this).remindAfter(session, next.coerceAtLeast(1_000L))
        MorningFlow.cancelSoon(this)
        stopSound()
        notifications.notify(TRACKING_ID, trackingNotification(session))
        if (before.preparing) return
        // ここから支度。鳴っている画面を朝のTODOに切り替える。
        WidgetUpdater.update(this)
        if (getSystemService(PowerManager::class.java).isInteractive) MorningLauncher.tryShow(this)
    }

    /** 今の歩数を読み直し、その間に活動とみなせる歩数に届いたか。 */
    private suspend fun movedNow(id: Long): Boolean {
        val before = store.session?.activeAt
        val seen = CompletableDeferred<Unit>()
        stepSeen = seen
        if (watchSteps(again = true)) withTimeoutOrNull(COUNT_WAIT_MS) { seen.await() }
        stepSeen = null
        val now = store.session?.takeIf { it.id == id } ?: return false
        return now.activeAt > 0 && now.activeAt != before
    }

    /** 予約の時刻になった。動いていれば延ばし、止まっていれば鳴らす。 */
    private suspend fun ringUnlessActive(id: Long) = awake {
        if (movedNow(id) || checkWalk(id)) return@awake
        if (!store.ringAgain(id)) return@awake
        val session = store.session ?: return@awake
        promote(trackingNotification(session, alert = !canOpenAlarm()), canStartHealthService(this), ringing = true)
        startRinging(session)
        track(session)
    }

    /** 鳴る1分前。動いていなければ、弱い振動と通知で知らせる。 */
    private suspend fun warnUnlessActive(id: Long) = awake {
        if (!movedNow(id) && !checkWalk(id) && store.session?.takeIf { it.id == id }?.preparing == true) {
            MorningFlow.postSoon(this)
        }
    }

    /** 静かだったアラームを鳴らし、鳴っている画面を出す。 */
    private fun startRinging(session: WakeSession) {
        MorningFlow.cancelSoon(this)
        ring()
        WidgetUpdater.update(this)
        // 通知の更新だけでは全画面にならないことがあるので、画面を直接開く。開けないときは、通知をもう一度目立たせる。
        if (!session.ringing || !canOpenAlarm()) return
        try {
            startActivity(Intent(this, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (error: RuntimeException) {
            Log.w("WakeSteps", "Could not open the alarm screen", error)
        }
    }

    private fun canOpenAlarm() = !inCall(this) && Settings.canDrawOverlays(this)

    /** 歩数を読む数秒の間、端末が眠らないようにする。 */
    private suspend fun awake(work: suspend () -> Unit) {
        val lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wakesteps:pace")
        lock.acquire(15_000L)
        try {
            work()
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    private suspend fun health(): HealthConnectClient? =
        client ?: healthClient(this)?.also { client = it }

    /** [from] から今までの1分刻みの歩数。読めなければ null。 */
    private suspend fun minutesSince(from: java.time.Instant): List<Long>? =
        withTimeoutOrNull(2_500) { health()?.stepsPerMinute(from, java.time.Instant.now()) }

    /**
     * 続けて歩いたかを見る。コードを読まずに外歩きの目標に達していれば、起床も済んだものとして終える（外出先で鳴り続けないようにするため）。
     * 支度の時間を過ぎていて、まだ目標に届かなくても続けて歩いていれば、静かにする。
     * 終えた・静かにした・もう終わっているときは true。
     */
    private suspend fun checkWalk(id: Long): Boolean {
        val before = store.session?.takeIf { it.id == id } ?: return true
        val from = store.records[before.date]?.alarmStartedAt ?: java.time.Instant.ofEpochMilli(before.startedAt)
        val perMinute = minutesSince(from) ?: return false
        val now = java.time.Instant.now()
        val session = store.session?.takeIf { it.id == id } ?: return true
        val result = judgeOutdoor(session.scheduledAt(java.time.ZoneId.systemDefault()), from, perMinute, store.settings.outdoorMin)
        if (result.minutes != session.walked) {
            store.saveOutdoorMinutes(session.date, result.minutes)
            WidgetUpdater.update(this)
        }
        if (result.reachedAt != null) {
            finishWake(id, WakeMethod.FALLBACK, result.reachedAt, guardSince = now)
            return true
        }
        if (!mustWalk(this, session)) return false
        val until = OutdoorWalk.lastRun(perMinute)?.let { from.plus(java.time.Duration.ofMinutes(it + 1L)).toEpochMilli() }
        if (!Pace.walkQuiets(until, session.activeAt, now.toEpochMilli(), session.interval)) return false
        markActive(id, checkNotNull(until))
        return true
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

    /** 代わりに続けて歩いて終える。起床の時刻は、アプリが気づいた時刻ではなく、実際に歩き終えた時刻にする。 */
    private suspend fun finishFallback(session: WakeSession) {
        val from = java.time.Instant.ofEpochMilli(session.fallbackAt)
        val perMinute = minutesSince(from)
        val now = java.time.Instant.now()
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
        val session = store.session ?: return
        val rings = session.rings
        val limit = AlarmVolume.limitFor(session.level)
        // 鳴らし直したら、画面のスキャナーは閉じた状態に戻る。音量も下げない。
        if (rings != fadeRings) store.scannerAt = 0
        if (player != null || ringtone != null) {
            // 鳴りっぱなしで再通知が来たら、新しい上限で10%から上げ直す。
            if (rings != fadeRings) {
                if (session.level >= 2 && vibrator == null) vibrate()
                startFade(rings, limit)
            }
            return
        }
        notifications.cancel(COMPLETE_ID)
        // 前日に尋ねたままの自己申告の通知は、次の朝のアラームが始まったら消す。
        notifications.cancel(SLEPT_NOTIFICATION)
        if (session.level >= 2) vibrate()
        // 同期した「通常」の曲があればそれを。無い・鳴らせないときは設定の音、さらに標準の音。
        player = Music.play(this, MUSIC_NORMAL, store, alarmAudio(), FADE_START, ::onTrackError)
        if (player != null) startFade(rings, limit) else startDefaultSound(rings, limit)
    }

    /** 本人がスキャナーを開いてから60秒と、歩いている間は音を20%に下げる。 */
    private fun isDucking() = walking || (lastStepAt > 0 && SystemClock.elapsedRealtime() - lastStepAt < STEPPING_MS) ||
        AlarmVolume.scannerDucked(store.scannerAt, System.currentTimeMillis())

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
        if (ringtone == null && store.session?.ringing == true) startDefaultSound(fadeRings, fadeLimit)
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
        fadeLimit = limit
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

    private fun trackingNotification(session: WakeSession, canRead: Boolean = true, alert: Boolean = false): Notification {
        val remaining = session.goal - session.steps
        val strict = mustWalk(this, session)
        val late = pastSuccessDeadline(
            session.date, session.scheduledWake, java.time.ZoneId.systemDefault(), java.time.Instant.now()
        )
        val lateHint = Coach.lateText(if (session.fallback) remaining else null)
        val title = when {
            session.preparing && !session.fallback -> Coach.stepTitle(MorningRoutine.next(store.checklist) ?: MorningStep.OUTSIDE)
            late -> lateHint.first
            session.ringing -> "起床アラーム"
            session.fallback -> "起床まであと ${remaining} 分歩く"
            strict -> Coach.OVERDUE_TITLE
            else -> Coach.ALARM_SCAN_TITLE
        }
        val builder = Notification.Builder(this, TRACKING_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(
                if (!canRead) "Health Connect の歩数とバックグラウンド読み取りの許可を確認してください。"
                else if (session.preparing && !session.fallback) if (strict) Coach.OVERDUE_TITLE else Coach.PREPARING
                else if (late) lateHint.second
                else if (session.fallback) "続けて歩いた時間 ${session.steps} / ${session.goal} 分"
                else if (strict) Coach.OVERDUE_HINT
                else Coach.ALARM_SCAN_HINT
            )
            .apply { if (session.fallback) setProgress(session.goal, session.steps, false) }
            .setContentIntent(if (session.preparing) todoIntent(this) else alarmScreen())
            // 静かだったアラームがまた鳴るときは、もう一度目に入る形で出す。
            .setOnlyAlertOnce(!alert)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_ALARM)
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        if (session.ringing) builder.setFullScreenIntent(alarmScreen(), true)
        if (Build.VERSION.SDK_INT >= 36 && session.fallback) {
            // Android 16: ロック画面とステータスバーに残りの分数を出し続ける（Live Updates）。
            builder.setStyle(
                Notification.ProgressStyle()
                    .setProgressSegments(listOf(Notification.ProgressStyle.Segment(session.goal).setColor(0xFFFF9F45.toInt())))
                    .setProgress(session.steps)
            )
            builder.setShortCriticalText("あと${remaining}分")
            builder.setFlag(Notification.FLAG_PROMOTED_ONGOING, true)
        }
        if (session.ringing) {
            val mute = PendingIntent.getForegroundService(
                this, 0, command(this, ACTION_SILENCE, session.id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(Notification.Action.Builder(null, if (strict) Coach.SOFTEN else Coach.SILENCE, mute).build())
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
        if (counting) sensors.unregisterListener(stepListener)
        runCatching { unregisterReceiver(screen) }
        MorningFlow.cancelSoon(this)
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

        /** 顔を検出した。歩いたのと同じく、次に鳴る時刻を延ばす。 */
        fun active(context: Context, id: Long) {
            context.startForegroundService(command(context, ACTION_ACTIVE, id))
        }

        /** 静かなアラームの、次に鳴る時刻になった。 */
        fun due(context: Context, id: Long) {
            context.startForegroundService(command(context, ACTION_DUE, id))
        }

        /** 鳴る1分前になった。 */
        fun soon(context: Context, id: Long) {
            context.startForegroundService(command(context, ACTION_SOON_CHECK, id))
        }

        private fun command(context: Context, action: String, id: Long) =
            Intent(context, WakeService::class.java).setAction(action).putExtra(SESSION_ID, id)
    }
}
