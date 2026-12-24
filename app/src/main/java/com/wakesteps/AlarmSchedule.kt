package com.wakesteps

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZonedDateTime

private const val ACTION_BEDTIME = "com.wakesteps.BEDTIME"
private const val ACTION_DAILY = "com.wakesteps.DAILY"
private const val ACTION_REMINDER = "com.wakesteps.REMINDER"
private const val ACTION_RESUME = "com.wakesteps.RESUME"
private const val ACTION_SOON = "com.wakesteps.SOON"
private const val ACTION_OUTDOOR = "com.wakesteps.OUTDOOR"
private const val ACTION_NOON = "com.wakesteps.NOON"
private const val ACTION_CONFIRM = "com.wakesteps.CONFIRM"
private const val ACTION_NIGHT = "com.wakesteps.NIGHT"
private const val ACTION_NIGHT_END = "com.wakesteps.NIGHT_END"
internal const val ACTION_AWAKE = "com.wakesteps.AWAKE"
internal const val ACTION_SLEPT_YES = "com.wakesteps.SLEPT_YES"
internal const val ACTION_SLEPT_NO = "com.wakesteps.SLEPT_NO"
internal const val SLEPT_DATE = "slept_date"
private val SYSTEM_ACTIONS = setOf(
    Intent.ACTION_LOCKED_BOOT_COMPLETED,
    Intent.ACTION_TIME_CHANGED,
    Intent.ACTION_TIMEZONE_CHANGED,
    Intent.ACTION_MY_PACKAGE_REPLACED
)
private const val TRIGGER_AT = "trigger_at"
private const val SESSION_ID = "session_id"

class AlarmSchedule(private val context: Context) {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val store = WakeStore(context)

    fun canSchedule() = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()

    fun scheduleDaily(settings: AlarmSettings): Boolean {
        val at = settings.nextWake(ZonedDateTime.now()).toInstant().toEpochMilli()
        if (!schedule(ACTION_DAILY, at)) return false
        store.recordDaily(at)
        return true
    }

    fun scheduleBedtime(settings: AlarmSettings): Boolean {
        val at = settings.nextBedtimeReminder(ZonedDateTime.now()).toInstant().toEpochMilli()
        if (!schedule(ACTION_BEDTIME, at)) return false
        store.recordBedtime(at)
        return true
    }

    fun reschedule(settings: AlarmSettings): Boolean =
        (scheduleDaily(settings) && scheduleBedtime(settings)).also {
            if (it) {
                scheduleNoon()
                scheduleNight(settings)
            }
        }

    /** 次の夜の決める画面の時刻に、夜の見守りを始める。 */
    fun scheduleNight(settings: AlarmSettings) {
        val at = Night.nextAsk(settings, ZonedDateTime.now()).toEpochMilli()
        if (schedule(ACTION_NIGHT, at)) store.recordNight(at)
    }

    /** 毎日正午：リカバリー散歩の締め切り。 */
    fun scheduleNoon() {
        val now = ZonedDateTime.now()
        var at = now.with(RECOVERY_DEADLINE)
        if (!at.isAfter(now)) at = at.plusDays(1)
        schedule(ACTION_NOON, at.toInstant().toEpochMilli())
    }

    /** 今夜の終わりに、夜の見守りを止める。 */
    internal fun scheduleNightEnd(at: Instant) {
        schedule(ACTION_NIGHT_END, at.toEpochMilli())
    }

    /**
     * 外歩きの確認の予約。[strict]（最初の起床から30分）は1分おきに画面オフでも確実に動かしたい。
     * setExactAndAllowWhileIdle は Doze 中だと9分ほどに1回までに間引かれるので、この間だけ setAlarmClock を使う。
     */
    fun scheduleOutdoorCheck(at: Instant, strict: Boolean = false) {
        schedule(ACTION_OUTDOOR, at.toEpochMilli(), alarmClock = strict)
    }

    /** 二度寝の確認の第2段階。Doze で遅れないよう setAlarmClock で予約する。 */
    fun scheduleConfirm(at: Long): Boolean = schedule(ACTION_CONFIRM, at)

    fun cancelConfirm() = cancel(ACTION_CONFIRM)

    fun cancelOutdoorCheck() = cancel(ACTION_OUTDOOR)

    fun cancelAll() {
        cancel(ACTION_CONFIRM)
        cancel(ACTION_DAILY)
        cancel(ACTION_BEDTIME)
        cancel(ACTION_NOON)
        cancel(ACTION_OUTDOOR)
        cancel(ACTION_NIGHT)
        cancel(ACTION_NIGHT_END)
        cancelReminder()
        store.recordNight(0)
        NightService.stop(context)
        SleepApi.unsubscribe(context)
        store.recordDaily(0)
        store.recordBedtime(0)
        store.clearConfirm()
        MorningFlow.end(context)
    }

    fun ensureDaily() = store.locked {
        if (!store.settings.enabled || !canSchedule()) return@locked
        restoreAlarms()
        MorningService.sync(context)
        NightService.sync(context)
        SleepApi.sync(context)
    }

    /** 消えた予約だけを入れ直す。裏からの確認でも呼ぶので、サービスは起動しない。 */
    fun restoreAlarms() = store.locked {
        val settings = store.settings
        if (!settings.enabled || !canSchedule()) return@locked
        if (store.dailyAt == 0L || pending(ACTION_DAILY) == null) scheduleDaily(settings)
        if (store.bedtimeAt == 0L || pending(ACTION_BEDTIME) == null) scheduleBedtime(settings)
        if (pending(ACTION_NOON) == null) scheduleNoon()
        if (store.outdoorPhase != null && pending(ACTION_OUTDOOR) == null) {
            scheduleOutdoorCheck(Instant.now().plusSeconds(60))
        }
        store.confirm?.let { if (pending(ACTION_CONFIRM) == null) scheduleConfirm(maxOf(it.fireAt, System.currentTimeMillis() + 1_000L)) }
        if (store.nightAt == 0L || pending(ACTION_NIGHT) == null) scheduleNight(settings)
        store.session?.let { session ->
            if (pending(ACTION_REMINDER) == null) {
                val remaining = session.reminderAt - System.currentTimeMillis()
                remindAfter(session, remaining.coerceAtLeast(1_000L))
                resumeTracking(session)
            }
        }
    }

    fun remindAfter(session: WakeSession, delay: Long, ring: Boolean = false) {
        val at = System.currentTimeMillis() + delay
        val elapsed = SystemClock.elapsedRealtime() + delay
        if (schedule(ACTION_REMINDER, at, session.id)) store.recordReminder(at, elapsed, ring)
        // 支度で静かになっている間だけ、鳴る1分前に知らせる。
        val warn = Pace.WARN_SEC * 1_000L
        if (store.session?.preparing == true && delay > warn) schedule(ACTION_SOON, at - warn, session.id) else cancel(ACTION_SOON)
    }

    fun resumeTracking(session: WakeSession) {
        schedule(ACTION_RESUME, System.currentTimeMillis() + 1_000L, session.id)
    }

    fun cancelReminder() {
        cancel(ACTION_REMINDER)
        cancel(ACTION_RESUME)
        cancel(ACTION_SOON)
    }

    private fun schedule(action: String, at: Long, session: Long = 0, alarmClock: Boolean = false): Boolean {
        if (!canSchedule()) return false
        val intent = Intent(context, AlarmReceiver::class.java).setAction(action)
            .putExtra(TRIGGER_AT, at).putExtra(SESSION_ID, session)
        return try {
            val trigger = PendingIntent.getBroadcast(
                context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            if (!alarmClock && (action == ACTION_BEDTIME || action == ACTION_OUTDOOR || action == ACTION_NOON || action == ACTION_NIGHT || action == ACTION_NIGHT_END)) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, trigger)
            } else {
                alarms.setAlarmClock(AlarmManager.AlarmClockInfo(at, openApp(context)), trigger)
            }
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun pending(action: String): PendingIntent? = PendingIntent.getBroadcast(
        context, 0, Intent(context, AlarmReceiver::class.java).setAction(action),
        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
    )

    private fun cancel(action: String) {
        pending(action)?.let {
            alarms.cancel(it)
            it.cancel()
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_AWAKE) {
            MorningFlow.answer(context)
            return
        }
        if (intent.action == ACTION_SLEPT_YES || intent.action == ACTION_SLEPT_NO) {
            // 尋ねた日（通知に持たせた日付）に記録する。日付がない・読めないときは何も書かない。
            val asked = intent.getStringExtra(SLEPT_DATE)?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
            if (asked != null) WakeRepository(context).recordSleptAgain(asked, intent.action == ACTION_SLEPT_YES)
            else context.getSystemService(NotificationManager::class.java).cancel(SLEPT_NOTIFICATION)
            return
        }
        if (intent.action == ACTION_OUTDOOR || intent.action == ACTION_NOON || intent.action == ACTION_CONFIRM) {
            val result = goAsync()
            val app = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    withTimeoutOrNull(9_000) {
                        when (intent.action) {
                            ACTION_NOON -> {
                                AlarmSchedule(app).scheduleNoon()
                                OutdoorCheck.noon(app)
                            }
                            ACTION_CONFIRM -> MorningFlow.confirmFired(app)
                            else -> OutdoorCheck.run(app)
                        }
                    }
                } finally {
                    result.finish()
                }
            }
            return
        }
        // 再起動・時刻変更・アプリ更新では予約が消えるので、ジム中なら止め忘れの確認を予約し直す。
        if (intent.action in SYSTEM_ACTIONS) GymCheck.restore(context, notifyIfDue = true)
        val store = WakeStore(context)
        store.locked { receive(context, intent, store) }
        // 寝る前に気づけるように、夜の決める画面の時刻にも許可を調べる（夜の声かけがオフでも）。
        if (intent.action == ACTION_NIGHT) {
            val result = goAsync()
            val app = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    withTimeoutOrNull(9_000) { GuardCheck.run(app) }
                } finally {
                    result.finish()
                }
            }
        }
    }

    private fun receive(context: Context, intent: Intent, store: WakeStore) {
        val settings = store.settings
        val schedule = AlarmSchedule(context)
        val session = store.session
        if (!settings.enabled || !schedule.canSchedule()) return

        when (intent.action) {
            ACTION_BEDTIME -> {
                val at = intent.getLongExtra(TRIGGER_AT, 0)
                if (at == 0L || at != store.bedtimeAt) return
                schedule.scheduleBedtime(settings)
                showBedtime(context, store)
            }
            ACTION_DAILY -> {
                val at = intent.getLongExtra(TRIGGER_AT, 0)
                if (at == 0L || at != store.dailyAt) return
                schedule.scheduleDaily(settings)
                if (session != null) return
                store.begin(settings, at, System.currentTimeMillis())
                val started = store.session ?: return
                // 起床のアラームが始まったら、その夜は終わり。
                NightService.stop(context)
                schedule.remindAfter(started, started.interval * 60_000L)
                WakeService.refresh(context, started.id, firstRing = true)
                WidgetUpdater.update(context)
            }
            ACTION_NIGHT -> {
                val at = intent.getLongExtra(TRIGGER_AT, 0)
                if (at == 0L || at != store.nightAt) return
                schedule.scheduleNight(settings)
                NightService.sync(context)
            }
            ACTION_NIGHT_END -> NightService.sync(context)
            ACTION_REMINDER -> {
                if (session == null || session.id != intent.getLongExtra(SESSION_ID, 0)) return
                if (session.reminderAt != intent.getLongExtra(TRIGGER_AT, 0)) return
                // 静かなときは、鳴らす前にサービスが歩数をもう一度確かめる。次の予約は、先に入れておく。
                schedule.remindAfter(session, session.interval * 60_000L, ring = session.ringing)
                if (session.ringing) WakeService.refresh(context, session.id) else WakeService.due(context, session.id)
            }
            ACTION_SOON -> {
                if (session == null || session.id != intent.getLongExtra(SESSION_ID, 0) || !session.preparing) return
                if (session.reminderAt - Pace.WARN_SEC * 1_000L != intent.getLongExtra(TRIGGER_AT, 0)) return
                WakeService.soon(context, session.id)
            }
            ACTION_RESUME -> {
                if (session != null && session.id == intent.getLongExtra(SESSION_ID, 0)) {
                    WakeService.refresh(context, session.id)
                }
            }
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {
                schedule.reschedule(settings)
                store.outdoorPhase?.let {
                    val now = Instant.now()
                    // 直近の起床から30分の間は、1分おきの確認に使う予約の種類（setAlarmClock）に揃える。
                    schedule.scheduleOutdoorCheck(now.plusSeconds(60), SleepWatch.strictNow(it, now))
                }
                // 再起動・更新で予約と通知が消えるので、確認が保留中なら第2段階を残り時間で予約し直す。
                store.confirm?.let {
                    schedule.scheduleConfirm(maxOf(it.fireAt, System.currentTimeMillis() + 1_000L))
                    MorningFlow.postGentle(context, it)
                }
                MorningService.sync(context)
                NightService.sync(context)
                SleepApi.sync(context)
                WidgetUpdater.update(context)
                if (session != null) {
                    val rebooted = intent.action == Intent.ACTION_LOCKED_BOOT_COMPLETED
                    val remaining = if (rebooted) {
                        session.reminderAt - System.currentTimeMillis()
                    } else {
                        session.reminderElapsed - SystemClock.elapsedRealtime()
                    }
                    schedule.remindAfter(session, remaining.coerceAtLeast(1_000L))
                    if (rebooted) schedule.resumeTracking(session)
                }
            }
        }
    }
}

private fun showBedtime(context: Context, store: WakeStore) {
    val repository = WakeRepository(context)
    val days = repository.lastSevenDays().values.toList()
    val state = Coach.bedtimeState(days, repository.streak, repository.waitingProposal() != null)
    val tomorrow = java.time.LocalDate.now().plusDays(1)
    val text = Coach.bedtimeText(state, tomorrow, store.settings.wakeTime(tomorrow), repository.streak)
    notifyCoach(context, BEDTIME_NOTIFICATION, text)
}

fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
    context, 0, Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
    PendingIntent.FLAG_IMMUTABLE
)

fun canStartHealthService(context: Context) = Build.VERSION.SDK_INT < 29 ||
    context.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

fun canNotify(context: Context) = context.getSystemService(NotificationManager::class.java)
    .areNotificationsEnabled()
