package com.wakesteps

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/** 調べた結果と Sleep API の時刻。ウィジェットと設定タブが調べ直さずに読めるよう、ロック解除前も読める場所に置く。 */
internal class GuardStore(context: Context) {
    val preferences = context.createDeviceProtectedStorageContext()
        .getSharedPreferences("guard", Context.MODE_PRIVATE)

    var problems: List<String>
        get() = preferences.getString("problems", null)?.split(',')?.filter { it.isNotEmpty() }.orEmpty()
        set(value) = preferences.edit().putString("problems", value.joinToString(",")).apply()

    var notified: Notified
        get() = Notified(
            preferences.getString("notified_date", null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            preferences.getString("notified_keys", null)?.split(',')?.toSet().orEmpty()
        )
        set(value) = preferences.edit().putString("notified_date", value.date?.toString())
            .putString("notified_keys", value.keys.joinToString(",")).apply()

    var sleep: SleepTimes
        get() {
            fun time(key: String) = preferences.getLong(key, 0L).takeIf { it > 0 }?.let(Instant::ofEpochMilli)
            return SleepTimes(
                time("sleep_registered"),
                preferences.getString("sleep_failure", null)?.let { runCatching { SleepFailure.valueOf(it) }.getOrNull() },
                time("sleep_failed"), time("sleep_data")
            )
        }
        private set(value) = preferences.edit()
            .putLong("sleep_registered", value.registeredAt?.toEpochMilli() ?: 0L)
            .putString("sleep_failure", value.failure?.name)
            .putLong("sleep_failed", value.failedAt?.toEpochMilli() ?: 0L)
            .putLong("sleep_data", value.lastDataAt?.toEpochMilli() ?: 0L)
            .apply()

    fun sleepRegistered(now: Instant) = synchronized(lock) {
        sleep = sleep.registered(now)
    }

    fun sleepFailed(reason: SleepFailure, now: Instant) = synchronized(lock) { sleep = sleep.copy(failure = reason, failedAt = now) }

    fun sleepReceived(now: Instant) = synchronized(lock) { sleep = sleep.copy(lastDataAt = now) }

    /** 登録を外したら、次に登録したときに数え直す。 */
    fun clearSleep() = synchronized(lock) { sleep = SleepTimes() }

    fun clampSleep(now: Instant) = synchronized(lock) {
        val before = sleep
        val after = before.clamped(now)
        if (after != before) sleep = after
    }

    private companion object {
        val lock = Any()
    }
}

/** 許可と Sleep API を調べて、外れていたら知らせる。1日1回の同期、夜の決める画面の時刻、アプリを開いたときに呼ぶ。 */
internal object GuardCheck {
    const val CHANNEL = "guard"
    const val TAB_SETTINGS = "settings"
    private const val NOTIFICATION = 14
    private const val OPEN_SETTINGS = 40
    /** BroadcastReceiver の持ち時間（約10秒）に、2つ合わせて収める。 */
    private const val ANSWER_TIMEOUT = 4_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    /** アプリの画面が出ている。1日1回の同期は、登録した直後（アプリを開いた直後）にも走る。 */
    @Volatile var appVisible = false

    /** アプリの画面から調べる。 */
    fun requestFromApp(context: Context) {
        val app = context.applicationContext
        scope.launch { run(app, onScreen = true) }
    }

    suspend fun run(context: Context, onScreen: Boolean = false) = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                check(context.applicationContext, onScreen)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Log.w("WakeSteps", "許可を確かめられませんでした。", error)
            }
        }
    }

    private suspend fun check(context: Context, onScreen: Boolean) {
        // ロック解除前は確かめられないので、前の結果をそのまま残す。
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return
        WakeSync.scheduleDaily(context)
        val wake = WakeStore(context)
        // 起床アラームがオンなら、初回設定は済んでいる（オンにするまで初回設定の画面が出る）。
        if (!wake.settings.enabled) return clear(context)
        // 直せるものは先に直す。
        runCatching { AlarmSchedule(context).restoreAlarms() }
            .onFailure { Log.w("WakeSteps", "予約を入れ直せませんでした。", it) }
        val registered = withTimeoutOrNull(ANSWER_TIMEOUT) { SleepApi.register(context) } != null
        val health = withTimeoutOrNull(ANSWER_TIMEOUT) { backgroundHealthGrant(context) }
        val missing = Permissions.check(context, health ?: true).filterNot { it.second }.map { it.first }
        val store = GuardStore(context)
        val now = Instant.now()
        store.clampSleep(now)
        val found = GuardRules.evaluate(
            wake.settings.enabled, missing, health != null, registered, Build.VERSION.SDK_INT >= 29,
            store.sleep, now, Duration.ofMillis(SystemClock.elapsedRealtime()), store.problems
        )
        apply(context, store, found, onScreen)
    }

    fun clear(context: Context) = apply(context, GuardStore(context), Findings(emptyList()))

    /** データが届いたら、次の確認を待たずに Sleep API の問題を消す。 */
    fun dataReceived(context: Context) {
        val store = GuardStore(context)
        val before = store.problems
        val after = before.filterNot { it == SLEEP_FAILED || it == SLEEP_STALE }
        if (after != before) apply(context, store, Findings(after, carried = after.toSet()))
    }

    private fun apply(context: Context, store: GuardStore, found: Findings, onScreen: Boolean = false) {
        val changed = store.problems != found.problems
        if (changed) store.problems = found.problems
        if (found.problems.isEmpty()) context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)
        else if (GuardRules.mayPost(found.problems, onScreen || appVisible)) notify(context, store, found)
        if (changed) WidgetUpdater.update(context)
    }

    private fun notify(context: Context, store: GuardStore, found: Findings) {
        // 通知を出せないときはウィジェットだけが頼り。知らせたことにはしない。
        if (!canNotify(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        // 夜に届くことがあるので、音と振動は出さない。
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "許可と記録の確認", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
                enableVibration(false)
            }
        )
        if (manager.getNotificationChannel(CHANNEL).importance == NotificationManager.IMPORTANCE_NONE) return
        val today = LocalDate.now()
        val before = store.notified
        val fresh = GuardRules.shouldNotify(found, today, before)
        val (title, body) = GuardRules.message(found.problems)
        // 出ているままなら、一部が直ったときに中身だけ新しくする。
        val shown = manager.activeNotifications.firstOrNull { it.id == NOTIFICATION }?.notification
        if (!fresh && (shown == null || shown.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString() == body &&
                shown.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == title)) return
        val open = if (!GuardRules.opensSettings(found.problems)) openApp(context) else PendingIntent.getActivity(
            context, OPEN_SETTINGS,
            Intent(context, MainActivity::class.java).putExtra(GymCheck.EXTRA_TAB, TAB_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        manager.notify(NOTIFICATION, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body.replace('\n', ' '))
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build())
        if (fresh) store.notified = GuardRules.notified(before, today, found.problems)
    }
}
