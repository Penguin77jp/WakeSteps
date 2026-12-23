package com.wakesteps

import android.app.KeyguardManager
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
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime

private const val NIGHT_CHANNEL = "night_watch"
private const val NIGHT_PROMPT_CHANNEL = "night_prompt"
private const val NIGHT_ID = 12
private const val NIGHT_PROMPT_ID = 13

/** 今夜。[date] は次の起床の日付。 */
internal data class Night(val date: LocalDate, val wake: Instant, val target: Instant) {
    companion object {
        fun of(settings: AlarmSettings, now: ZonedDateTime): Night {
            val wake = settings.nextWake(now)
            return Night(wake.toLocalDate(), wake.toInstant(), NightRules.target(wake.toInstant(), settings.phoneLead))
        }

        /** 次に決める画面の時刻が来るのはいつか。今夜の分を過ぎていれば、次の夜。 */
        fun nextAsk(settings: AlarmSettings, now: ZonedDateTime): Instant {
            var from = now
            while (true) {
                val wake = settings.nextWake(from)
                val ask = NightRules.askAt(NightRules.target(wake.toInstant(), settings.phoneLead))
                if (ask > now.toInstant()) return ask
                from = wake
            }
        }
    }
}

/** 夜の声かけの画面を出す。 */
internal object NightLauncher {
    /** いま夜の画面が前に出ている。重ねて開かない。 */
    @Volatile var visible = false

    fun screen(context: Context, action: NightAction): Intent =
        Intent(context, NightActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(NightActivity.EXTRA_ACTION, action.name)

    /** 「他のアプリの上に表示」があれば画面を開き、なければ通知で代わりにする。 */
    fun show(context: Context, action: NightAction, date: LocalDate) {
        if (visible) return
        if (Settings.canDrawOverlays(context)) {
            try {
                context.startActivity(screen(context, action))
                return
            } catch (error: RuntimeException) {
                Log.w("WakeSteps", "Could not open the night screen", error)
            }
        }
        post(context, action, date)
    }

    private fun post(context: Context, action: NightAction, date: LocalDate) {
        if (!canNotify(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        createChannels(manager)
        val open = PendingIntent.getActivity(
            context, 30, screen(context, action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        manager.notify(NIGHT_PROMPT_ID, Notification.Builder(context, NIGHT_PROMPT_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (action == NightAction.ASK) Coach.NIGHT_ASK_QUESTION else Coach.NIGHT_STOP_QUESTION)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build())
        // 通知は画面と違って離れたことが分からないので、出した時点で次の予定を決める（通知を重ねない）。
        WakeStore(context).updateNight(date) {
            if (action == NightAction.ASK) NightRules.asked(it) else NightRules.extendQuietly(it, Instant.now())
        }
    }

    fun cancelPrompt(context: Context) =
        context.getSystemService(NotificationManager::class.java).cancel(NIGHT_PROMPT_ID)

    fun createChannels(manager: NotificationManager) {
        manager.createNotificationChannel(NotificationChannel(NIGHT_CHANNEL, "夜の見守り", NotificationManager.IMPORTANCE_LOW))
        // 夜は気持ちを高ぶらせないので、代わりの通知も音と振動を出さない。
        manager.createNotificationChannel(
            NotificationChannel(NIGHT_PROMPT_CHANNEL, "夜の声かけ", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
                enableVibration(false)
            }
        )
    }
}

/**
 * 決める画面の時刻から夜の終わり（起床の90分前）まで動くフォアグラウンドサービス。画面オンとロック解除を受け取り、
 * 画面を使っている間だけ次の時刻まで待つ。画面が消えている間は何もしない。判断は [NightRules]。
 */
class NightService : Service() {
    private lateinit var store: WakeStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var timer: Job? = null
    private var receiverRegistered = false
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            evaluate(unlocked = intent.action == Intent.ACTION_USER_PRESENT)
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = WakeStore(this)
        NightLauncher.createChannels(getSystemService(NotificationManager::class.java))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!promote() || !wanted(this)) {
            finishNight()
            return START_NOT_STICKY
        }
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
        // 画面が消えたまま夜の終わりを過ぎても止まるように、終わりの時刻を予約する。
        AlarmSchedule(this).scheduleNightEnd(NightRules.end(Night.of(store.settings, ZonedDateTime.now()).wake))
        evaluate()
        return START_STICKY
    }

    private fun evaluate(unlocked: Boolean = false) {
        timer?.cancel()
        if (!wanted(this)) return finishNight()
        val zoned = ZonedDateTime.now()
        val now = zoned.toInstant()
        val night = Night.of(store.settings, zoned)
        val interactive = getSystemService(PowerManager::class.java).isInteractive
        val locked = !unlocked && getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val decision = store.locked {
            val state = store.night(night.date)
            val result = NightRules.decide(
                now, night.wake, night.target, state, enabled = true, inUse = interactive && !locked,
                inCall = inCall(this), ringing = store.session != null
            )
            if (result.state != state) store.updateNight(night.date) { result.state }
            result
        }
        if (decision.action != NightAction.NONE) NightLauncher.show(this, decision.action, night.date)
        val next = decision.next ?: return
        if (!interactive) return
        timer = scope.launch {
            delay(Duration.between(Instant.now(), next).toMillis().coerceAtLeast(1_000L))
            evaluate()
        }
    }

    private fun finishNight() {
        timer?.cancel()
        NightLauncher.cancelPrompt(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun promote(): Boolean = try {
        val notification = Notification.Builder(this, NIGHT_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(Coach.NIGHT_RESIDENT_TITLE)
            .setContentText(Coach.NIGHT_RESIDENT_BODY)
            .setContentIntent(openApp(this))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NIGHT_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else startForeground(NIGHT_ID, notification)
        true
    } catch (error: RuntimeException) {
        Log.w("WakeSteps", "NightService could not start in the foreground", error)
        false
    }

    override fun onDestroy() {
        scope.cancel()
        if (receiverRegistered) runCatching { unregisterReceiver(screen) }
        super.onDestroy()
    }

    companion object {
        /** いま夜の見守りが要るか。 */
        internal fun wanted(context: Context): Boolean {
            val store = WakeStore(context)
            val settings = store.settings
            if (!settings.enabled || !store.nightEnabled || store.session != null) return false
            val now = ZonedDateTime.now()
            val night = Night.of(settings, now)
            return NightRules.active(now.toInstant(), night.wake, night.target, store.night(night.date))
        }

        /** 夜の見守りが要る時間なら動かし、そうでなければ止める。起動が拒否されても落ちない。 */
        fun sync(context: Context) {
            if (!wanted(context)) return stop(context)
            try {
                context.startForegroundService(Intent(context, NightService::class.java))
            } catch (error: RuntimeException) {
                // バックグラウンドからの起動が拒否された。次に開いたときや次の予約で、またやり直す。
                Log.w("WakeSteps", "NightService start was not allowed", error)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, NightService::class.java))
            context.getSystemService(NotificationManager::class.java).cancel(NIGHT_ID)
            NightLauncher.cancelPrompt(context)
        }
    }
}
