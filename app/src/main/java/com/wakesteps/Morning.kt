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
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

private const val MORNING_CHANNEL = "morning_walk"
private const val GENTLE_CHANNEL = "gentle_check"
private const val MORNING_ID = 5
private const val GENTLE_ID = 6
private const val PROMPT_ID = 7
private const val SOON_ID = 8
private const val PROMPT_CHANNEL = "morning_prompt"
private const val ACTION_GENTLE = "com.wakesteps.GENTLE"
private const val GENTLE_SOUND_MAX_MS = 30_000L
private const val GENTLE_FADE_MS = 12_000L

/** 二度寝の確認（優しい確認→3分後の確定）の流れ。 */
internal object MorningFlow {
    /** 確認を始めた時点が、直近の起床から30分以内だったか。 */
    private fun strictFor(store: WakeStore, confirm: GentleConfirm): Boolean =
        SleepWatch.strictNow(store.outdoorPhase, Instant.ofEpochMilli(confirm.startedAt))

    /** 第1段階：静止を検知した。通知・弱い振動・音を出し、数分後（厳しい間は2分、ふだんは3分）の第2段階を予約する。 */
    fun beginGentle(context: Context, now: Instant) {
        val store = WakeStore(context)
        val text = pickAvoiding(Coach.gentleChecks.size, store.recent("text"))
        val strict = SleepWatch.strictNow(store.outdoorPhase, now)
        val fireAt = now.plus(Duration.ofMinutes(SleepWatch.confirmMin(strict))).toEpochMilli()
        store.startConfirm(now.toEpochMilli(), fireAt, text)
        if (!AlarmSchedule(context).scheduleConfirm(fireAt)) {
            // 第2段階を予約できないなら、確認だけ出して放置することはしない。
            store.clearConfirm()
            return
        }
        store.used("text", text)
        postGentle(context, store.confirm ?: return)
        MorningService.start(context, gentle = true)
    }

    fun postGentle(context: Context, confirm: GentleConfirm) {
        if (!canNotify(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        createChannels(manager)
        val (title, body) = Coach.gentleChecks[confirm.text.coerceIn(Coach.gentleChecks.indices)]
        val store = WakeStore(context)
        val strict = strictFor(store, confirm)
        val waitMs = (confirm.fireAt - confirm.startedAt).coerceAtLeast(60_000L)
        val builder = Notification.Builder(context, GENTLE_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setSubText(Coach.gentleFact(Duration.ofMillis(waitMs).toMinutes()))
            .setStyle(Notification.BigTextStyle().bigText(if (strict) body + "\n" + Coach.GENTLE_STRICT_HINT else body))
            .setContentIntent(openApp(context))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setTimeoutAfter(waitMs)
        if (!strict) {
            val awake = PendingIntent.getBroadcast(
                context, 2, Intent(context, AlarmReceiver::class.java).setAction(ACTION_AWAKE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(Notification.Action.Builder(null, Coach.GENTLE_BUTTON, awake).build())
        } else if (store.entranceHash != null) {
            // 最初の30分は「起きてる」では止まらない。玄関のコードを読むと止まる。
            val scan = PendingIntent.getActivity(
                context, 9, Intent(context, ScanActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(Notification.Action.Builder(null, Coach.GENTLE_SCAN_BUTTON, scan).build())
        }
        manager.notify(GENTLE_ID, builder.build())
    }

    /** 「起きてる」、または画面オン（ロック解除）：確認をやめ、10分は確認し直さない。音は本体が見て止める。 */
    fun answer(context: Context) {
        val store = WakeStore(context)
        val confirm = store.confirm ?: return
        // 最初の30分は、応答やロック解除では確認を解かない。
        if (!SleepWatch.answerDismisses(strictFor(store, confirm))) return
        store.answerAwake(System.currentTimeMillis())
        dropConfirm(context)
    }

    /**
     * 歩いた、顔を検出した、玄関のコードを読んだ。起きている確かな印なので、確認を取り消し、
     * 静止を見る窓をこの時刻から数え直す。
     */
    fun activity(context: Context) {
        val store = WakeStore(context)
        store.activityAt = Instant.now()
        if (store.confirm == null) return
        store.clearConfirm()
        dropConfirm(context)
    }

    /** 3分たった。無反応で画面が消えたまま動いていなければ二度寝と確定して鳴らし直す。 */
    suspend fun confirmFired(context: Context) {
        val store = WakeStore(context)
        val confirm = store.confirm ?: return
        val phase = store.outdoorPhase
        if (phase == null || !store.settings.enabled) return end(context)
        val now = Instant.now()
        val noon = phase.date.atTime(RECOVERY_DEADLINE).atZone(ZoneId.systemDefault()).toInstant()
        val interactive = context.getSystemService(PowerManager::class.java).isInteractive
        val strict = strictFor(store, confirm)
        val steps = if ((interactive && !strict) || now >= noon) null
        else withTimeoutOrNull(4_000) { healthClient(context)?.stepsBetween(Instant.ofEpochMilli(confirm.startedAt), now) }
        if (!SleepWatch.confirmSleep(true, now, noon, interactive, steps, strict)) {
            // 画面オンか歩いていれば起きている。正午を過ぎていたら何もせず終わる。
            if (now < noon) store.answerAwake(System.currentTimeMillis()) else store.clearConfirm()
            dropConfirm(context)
            return
        }
        val session = store.rewakeIfPending(System.currentTimeMillis())
        if (session == null) return discard(context)
        dropConfirm(context)
        val schedule = AlarmSchedule(context)
        schedule.cancelOutdoorCheck()
        MorningService.stop(context)
        schedule.remindAfter(session, session.interval * 60_000L)
        WakeService.refresh(context, session.id, firstRing = true)
        WidgetUpdater.update(context)
    }

    /** 外歩きの達成・正午・アラーム無効化など、朝の見守りを終えるとき。 */
    fun end(context: Context) {
        WakeStore(context).clearConfirm()
        dropConfirm(context)
        cancelPrompt(context)
        MorningService.stop(context)
        WidgetUpdater.update(context)
    }

    fun discard(context: Context) {
        WakeStore(context).clearConfirm()
        dropConfirm(context)
    }

    private fun dropConfirm(context: Context) {
        AlarmSchedule(context).cancelConfirm()
        context.getSystemService(NotificationManager::class.java).cancel(GENTLE_ID)
    }

    /** 支度中に動きが止まり、1分後に鳴る。弱い振動と通知で知らせる。 */
    fun postSoon(context: Context) {
        // 鳴る時刻に支度の時間を過ぎていれば、少し歩いても延びない。
        val ringsAt = System.currentTimeMillis() + Pace.WARN_SEC * 1_000L
        val overdue = WakeStore(context).session?.let { mustWalk(context, it, ringsAt) } == true
        weakVibration(context)
        if (!canNotify(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        createChannels(manager)
        manager.notify(SOON_ID, Notification.Builder(context, GENTLE_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(Coach.SOON_TITLE)
            .setContentText(if (overdue) Coach.OVERDUE_TITLE + "。" else Coach.SOON_TEXT)
            .setContentIntent(todoIntent(context))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setTimeoutAfter(Pace.WARN_SEC * 1_000L)
            .build())
    }

    fun cancelSoon(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(SOON_ID)

    fun cancelPrompt(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(PROMPT_ID)

    fun createChannels(manager: NotificationManager) {
        manager.createNotificationChannel(NotificationChannel(MORNING_CHANNEL, "朝の外歩き", NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(
            NotificationChannel(PROMPT_CHANNEL, "朝の手順", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
                enableVibration(false)
            }
        )
        // 通知そのものは無音。音と振動はサービスが鳴らす。
        manager.createNotificationChannel(
            NotificationChannel(GENTLE_CHANNEL, "朝の確認", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                enableVibration(false)
            }
        )
    }
}

/**
 * 朝のTODO画面を出す。「他のアプリの上に表示」を許可していれば裏からでも画面を開き、
 * 許可がなければ通知（タップで画面が開く）で代わりにする。出すかどうかは [MorningRoutine.shouldShow] で決める。
 */
internal object MorningLauncher {
    /** いまの画面オン中にすでに出したか。画面オフで戻す。 */
    @Volatile var shownThisScreenOn = false

    fun screen(context: Context): Intent =
        Intent(context, MorningRoutineActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun dismissed(context: Context) {
        WakeStore(context).morningDismissedAt = Instant.now()
        cancelPrompt(context)
    }

    private fun cancelPrompt(context: Context) = MorningFlow.cancelPrompt(context)

    /** [again] は布団でスマホを見続けているとき。同じ画面オン中でももう一度出す。 */
    fun tryShow(context: Context, again: Boolean = false): Boolean {
        val store = WakeStore(context)
        val now = Instant.now()
        val phase = store.outdoorPhase
        val session = store.session
        val show = MorningRoutine.shouldShow(
            active = session?.preparing == true || WidgetRules.phaseActive(phase, now.atZone(ZoneId.systemDefault())),
            ringing = session != null && !session.preparing, inCall = inCall(context), shownThisScreenOn = shownThisScreenOn && !again,
            dismissedAt = store.morningDismissedAt, now = now, gentlePending = store.confirm != null,
            entranceDone = MorningStep.ENTRANCE in store.checklist,
            walking = store.walkingUntil?.let { now < it } == true, phoneInBed = again
        )
        if (!show) return false
        shownThisScreenOn = true
        if (Settings.canDrawOverlays(context)) {
            try {
                context.startActivity(screen(context))
                return true
            } catch (error: RuntimeException) {
                Log.w("WakeSteps", "Could not open the morning screen", error)
            }
        }
        postPrompt(context, store)
        return true
    }

    private fun postPrompt(context: Context, store: WakeStore) {
        if (!canNotify(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        MorningFlow.createChannels(manager)
        val phase = store.outdoorPhase
        val (title, text) = Coach.residentText(
            MorningRoutine.next(store.checklist) ?: MorningStep.OUTSIDE, phase?.minutes ?: store.session?.walked ?: 0,
            phase?.target ?: store.settings.outdoorMin
        )
        manager.notify(PROMPT_ID, Notification.Builder(context, PROMPT_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(todoIntent(context))
            .setAutoCancel(true)
            .build())
    }
}

/** 弱い振動を1回。途中で止めるときは、返した [Vibrator] を使う。 */
private fun weakVibration(context: Context): Vibrator? {
    val device = if (Build.VERSION.SDK_INT >= 31) {
        context.getSystemService(VibratorManager::class.java).defaultVibrator
    } else {
        @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)
    }
    if (!device.hasVibrator()) return null
    val amplitude = if (device.hasAmplitudeControl()) 60 else VibrationEffect.DEFAULT_AMPLITUDE
    device.vibrate(
        VibrationEffect.createWaveform(longArrayOf(0, 250, 300, 250), intArrayOf(0, amplitude, 0, amplitude), -1),
        alarmAudio()
    )
    return device
}

private fun alarmAudio() = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_ALARM)
    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
    .build()

/** 通話・着信中か。朝の画面も夜の画面も、この間は出さない。 */
internal fun inCall(context: Context): Boolean {
    val mode = context.getSystemService(AudioManager::class.java).mode
    return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION ||
        mode == AudioManager.MODE_RINGTONE
}

internal fun todoIntent(context: Context): PendingIntent = PendingIntent.getActivity(
    context, 8, MorningLauncher.screen(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
)

/**
 * 外歩きの判定中だけ動く軽量なフォアグラウンドサービス。静かな常駐通知で外歩きの進みを見せる。
 * 優しい確認の間は、ここで弱い音と振動を鳴らす。外歩き達成・正午・アラーム無効化・二度寝の再鳴動で止まる。
 */
class MorningService : Service() {
    private lateinit var store: WakeStore
    private lateinit var notifications: NotificationManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loop: Job? = null
    private var gentle: Job? = null
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var receiverRegistered = false
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> MorningLauncher.shownThisScreenOn = false
                Intent.ACTION_SCREEN_ON -> MorningLauncher.tryShow(context)
                // ロック解除は起きている印。確認中なら応答として扱う。
                Intent.ACTION_USER_PRESENT -> {
                    MorningFlow.answer(context)
                    MorningLauncher.tryShow(context)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = WakeStore(this)
        notifications = getSystemService(NotificationManager::class.java)
        MorningFlow.createChannels(notifications)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val wantsSound = intent?.action == ACTION_GENTLE
        if (!promote(media = wantsSound)) return stopNow()
        if (!active()) return stopNow()
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            // USER_PRESENT はシステムUI（別の uid）が送るので、NOT_EXPORTED では届かない。どれも保護されたブロードキャスト。
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(screen, filter, RECEIVER_EXPORTED)
            else registerReceiver(screen, filter)
            receiverRegistered = true
        }
        if (loop?.isActive != true) {
            loop = scope.launch {
                while (isActive) {
                    if (!active()) { stopNow(); break }
                    notifications.notify(MORNING_ID, residentNotification())
                    stopIfWalking()
                    delay(30_000)
                }
            }
        }
        if (wantsSound) startGentle()
        return START_STICKY
    }

    /** 確認中だけ、30秒おきに歩数を見る。確認の開始以降に5歩以上歩いていれば、起きていると見なして解除する。 */
    private suspend fun stopIfWalking() {
        val confirm = store.confirm ?: return
        val steps = withTimeoutOrNull(5_000) {
            healthClient(this@MorningService)?.stepsBetween(Instant.ofEpochMilli(confirm.startedAt), Instant.now())
        }
        val strict = SleepWatch.strictNow(store.outdoorPhase, Instant.ofEpochMilli(confirm.startedAt))
        if ((steps ?: 0L) >= SleepWatch.walkSteps(strict)) MorningFlow.activity(this)
    }

    private fun active(): Boolean {
        val phase = store.outdoorPhase ?: return false
        return Instant.now() < phase.date.atTime(RECOVERY_DEADLINE).atZone(ZoneId.systemDefault()).toInstant()
    }

    private fun stopNow(): Int {
        stopGentleSound()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        return START_NOT_STICKY
    }

    private fun promote(media: Boolean): Boolean = try {
        val notification = residentNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                if (media) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
            startForeground(MORNING_ID, notification, type)
        } else startForeground(MORNING_ID, notification)
        true
    } catch (error: RuntimeException) {
        Log.w("WakeSteps", "MorningService could not start in the foreground", error)
        false
    }

    private fun residentNotification(): Notification {
        val phase = store.outdoorPhase
        val minutes = phase?.minutes ?: 0
        val target = phase?.target ?: store.settings.outdoorMin
        val next = MorningRoutine.next(store.checklist) ?: MorningStep.OUTSIDE
        val (title, text) = Coach.residentText(next, minutes, target)
        val builder = Notification.Builder(this, MORNING_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(todoIntent(this))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        if (Build.VERSION.SDK_INT >= 36) {
            // Android 16: ロック画面とステータスバーに外歩きの進みを出し続ける（Live Updates）。
            builder.setStyle(
                Notification.ProgressStyle()
                    .setProgressSegments(listOf(Notification.ProgressStyle.Segment(target).setColor(0xFFFF9F45.toInt())))
                    .setProgress(minutes.coerceAtMost(target))
            )
            builder.setShortCriticalText("$minutes/${target}分")
            builder.setFlag(Notification.FLAG_PROMOTED_ONGOING, true)
        }
        return builder.build()
    }

    private fun startGentle() {
        if (gentle?.isActive == true) return
        val confirm = store.confirm ?: return
        gentle = scope.launch {
            vibrator = weakVibration(this@MorningService)
            val started = SystemClock.elapsedRealtime()
            playSound()
            // 確認が取り消されたら（応答・画面オン・二度寝の確定）すぐ止める。最大30秒で自動停止。
            while (isActive && store.confirm?.startedAt == confirm.startedAt) {
                val elapsed = SystemClock.elapsedRealtime() - started
                if (elapsed >= GENTLE_SOUND_MAX_MS) break
                val volume = fadeVolume(elapsed, GENTLE_FADE_MS, 0.1f, 0.4f)
                player?.setVolume(volume, volume)
                delay(250)
            }
            stopGentleSound()
        }
    }

    /** 同期した「静か」の曲を1つ選んで鳴らす。無い・鳴らせないときは wake_chime。 */
    private fun playSound() {
        player = Music.play(this, MUSIC_QUIET, store, alarmAudio(), 0.1f, ::onSoundError) ?: playChime()
    }

    private fun playChime(): MediaPlayer? = try {
        MediaPlayer.create(this, R.raw.wake_chime, alarmAudio(), 0)?.apply {
            setWakeMode(this@MorningService, PowerManager.PARTIAL_WAKE_LOCK)
            isLooping = true
            setVolume(0.1f, 0.1f)
            start()
        }.also { player = it }
    } catch (error: RuntimeException) {
        Log.w("WakeSteps", "Could not play the gentle check sound", error)
        null
    }

    /** 曲の再生が途中で失敗したとき。確認が続いていれば wake_chime に切り替える。 */
    private fun onSoundError() {
        player?.release()
        player = null
        if (gentle?.isActive == true) playChime()
    }

    private fun stopGentleSound() {
        vibrator?.cancel()
        vibrator = null
        player?.release()
        player = null
    }

    override fun onDestroy() {
        scope.cancel()
        stopGentleSound()
        if (receiverRegistered) runCatching { unregisterReceiver(screen) }
        super.onDestroy()
    }

    companion object {
        /** 外歩きの判定中なら動かし、そうでなければ止める。起動が拒否されても落ちない。 */
        fun sync(context: Context) {
            val store = WakeStore(context)
            if (store.outdoorPhase != null) start(context, gentle = false) else stop(context)
        }

        fun start(context: Context, gentle: Boolean) {
            val intent = Intent(context, MorningService::class.java)
            if (gentle) intent.action = ACTION_GENTLE
            try {
                context.startForegroundService(intent)
            } catch (error: RuntimeException) {
                // バックグラウンドからの起動が拒否された。次に開いたときや次の確認で、またやり直す。
                Log.w("WakeSteps", "MorningService start was not allowed", error)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MorningService::class.java))
            context.getSystemService(NotificationManager::class.java).cancel(MORNING_ID)
        }
    }
}
