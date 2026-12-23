package com.wakesteps

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** ジム1回分。[estimated] は止め忘れで終了時刻を仮に決めたもの。 */
data class GymSession(val start: Instant, val end: Instant, val estimated: Boolean = false) {
    val minutes: Long get() = Duration.between(start, end).toMinutes()
}

data class GymWeek(val days: Int, val minutes: Long, val sessions: List<GymSession>)

/** ジムの記録の計算。端末に依存しないので単体テストできる。 */
object GymRules {
    val CHECK_AFTER: Duration = Duration.ofHours(3)
    const val DEFAULT_MIN = 60L
    const val MIN_SESSION_MIN = 20L

    fun checkAt(start: Instant): Instant = start.plus(CHECK_AFTER)

    /** 止め忘れのまま日付が変わったら、開始＋[DEFAULT_MIN] 分で仮に閉じる。 */
    fun closeIfStale(start: Instant, now: Instant, zone: ZoneId): GymSession? {
        if (start.atZone(zone).toLocalDate() >= now.atZone(zone).toLocalDate()) return null
        return GymSession(start, start.plus(Duration.ofMinutes(DEFAULT_MIN)), estimated = true)
    }

    /** 月曜始まりの週。ジムの回数は20分以上の記録がある日数で数える。 */
    fun week(sessions: List<GymSession>, today: LocalDate, zone: ZoneId): GymWeek {
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val inWeek = sessions.filter {
            val date = it.start.atZone(zone).toLocalDate()
            date >= monday && date <= today
        }.sortedBy { it.start }
        val days = inWeek.filter { it.minutes >= MIN_SESSION_MIN }.map { it.start.atZone(zone).toLocalDate() }.toSet().size
        return GymWeek(days, inWeek.sumOf { it.minutes }, inWeek)
    }

    fun encode(sessions: List<GymSession>): String =
        sessions.joinToString(";") { "${it.start.toEpochMilli()},${it.end.toEpochMilli()},${if (it.estimated) 1 else 0}" }

    fun decode(text: String?): List<GymSession> = text.orEmpty().split(';').mapNotNull { row ->
        val parts = row.split(',')
        if (parts.size != 3) return@mapNotNull null
        val start = parts[0].toLongOrNull() ?: return@mapNotNull null
        val end = parts[1].toLongOrNull() ?: return@mapNotNull null
        if (end <= start) return@mapNotNull null
        GymSession(Instant.ofEpochMilli(start), Instant.ofEpochMilli(end), parts[2] == "1")
    }
}

/**
 * ジムの開始・終了を端末保護ストレージに保存する。
 * 開始時刻は押した瞬間に同期書き込み（commit）するので、ジム中にアプリが落ちても、
 * 強制終了や端末の再起動があっても失われない。画面の状態には持たず、毎回ここから読む。
 */
class GymLog(private val context: Context) {
    private val store = WakeStore(context)
    private val preferences = store.preferences

    /** 進行中のジムの開始時刻。止め忘れのまま日付が変わっていたら仮に閉じてから返す。 */
    fun running(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): Instant? = store.locked {
        val start = preferences.getLong(RUNNING, 0).takeIf { it > 0 }?.let(Instant::ofEpochMilli) ?: return@locked null
        val stale = GymRules.closeIfStale(start, now, zone) ?: return@locked start
        val previous = sessions()
        save(previous, previous + stale, running = null)
        null
    }

    fun sessions(): List<GymSession> = GymRules.decode(preferences.getString(SESSIONS, null))

    fun start(now: Instant = Instant.now()) = store.locked {
        if (running(now) != null) return@locked
        check(preferences.edit().putLong(RUNNING, now.toEpochMilli()).remove(CHECKED).commit()) { "ジムの開始を保存できませんでした。" }
        GymCheck.schedule(context, GymRules.checkAt(now))
    }

    /** 記録の終了時刻を直す。直した記録は推定ではなくなる。開始より前や未来は受け付けない。 */
    fun changeEnd(start: Instant, end: Instant, now: Instant = Instant.now()): Boolean = store.locked {
        if (end <= start || end > now) return@locked false
        val active = running(now)
        val all = sessions()
        if (all.none { it.start == start }) return@locked false
        save(all, all.map { if (it.start == start) GymSession(start, end) else it }, active)
        true
    }

    fun delete(start: Instant) = store.locked {
        val active = running()
        val all = sessions()
        save(all, all.filterNot { it.start == start }, active)
    }

    /** 止め忘れの確認を、この開始時刻についてもう送ったか。 */
    fun checked(start: Instant): Boolean = preferences.getLong(CHECKED, 0) == start.toEpochMilli()

    fun markChecked(start: Instant) {
        preferences.edit().putLong(CHECKED, start.toEpochMilli()).commit()
    }

    /** [end] で終える。開始より前や未来の時刻は受け付けない。 */
    fun finish(end: Instant, now: Instant = Instant.now()): Boolean = store.locked {
        val start = running(now) ?: return@locked false
        if (end <= start || end > now) return@locked false
        val previous = sessions()
        save(previous, previous + GymSession(start, end), running = null)
        true
    }

    private fun save(previous: List<GymSession>, sessions: List<GymSession>, running: Instant?) {
        val editor = preferences.edit().putString(SESSIONS, GymRules.encode(sessions))
        ActivityStore(context).invalidateGymDays(editor, previous, sessions)
        if (running == null) editor.remove(RUNNING) else editor.putLong(RUNNING, running.toEpochMilli())
        check(editor.commit()) { "ジムの記録を保存できませんでした。" }
        if (running == null) GymCheck.cancel(context)
    }

    private companion object {
        const val RUNNING = "gym_running"
        const val SESSIONS = "gym_sessions"
        const val CHECKED = "gym_checked"
    }
}

/** 開始から3時間たってもジムが続いていたら、止め忘れかを1回だけ聞く。 */
object GymCheck {
    private const val CHANNEL = "gym"
    // 5 は朝の外歩きの常駐通知が使う。
    private const val NOTIFICATION = 15
    private const val OLD_NOTIFICATION = 5
    const val EXTRA_TAB = "tab"
    const val TAB_EXERCISE = "exercise"

    fun schedule(context: Context, at: Instant) {
        context.getSystemService(AlarmManager::class.java)
            .setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), pending(context))
    }

    /**
     * 強制終了や再起動で予約が消えても、ジム中なら確認を予約し直す。
     * 確認の時刻を過ぎていて、まだ送っていなければ [notifyIfDue] のときだけすぐ送る（アプリを開いたときは画面で見えるので送らない）。
     */
    fun restore(context: Context, notifyIfDue: Boolean, now: Instant = Instant.now()) {
        val log = GymLog(context)
        val start = log.running(now) ?: return
        val at = GymRules.checkAt(start)
        when {
            at > now -> schedule(context, at)
            notifyIfDue && !log.checked(start) -> {
                log.markChecked(start)
                notify(context)
            }
        }
    }

    fun cancel(context: Context) {
        context.getSystemService(AlarmManager::class.java).cancel(pending(context))
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancel(NOTIFICATION)
        // 以前の版が出した通知。同じ番号の朝の通知は消さないように、チャンネルで見分ける。
        if (manager.activeNotifications.any { it.id == OLD_NOTIFICATION && it.notification.channelId == CHANNEL }) {
            manager.cancel(OLD_NOTIFICATION)
        }
    }

    private fun pending(context: Context) = PendingIntent.getBroadcast(
        context, 0, Intent(context, GymCheckReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun notify(context: Context) {
        if (!canNotify(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "ジム", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            context, 2,
            Intent(context, MainActivity::class.java).putExtra(EXTRA_TAB, TAB_EXERCISE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        manager.notify(NOTIFICATION, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("ジムはもう終わった？")
            .setContentText("終わっていたら、終わった時刻を入れておこう。")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build())
    }
}

class GymCheckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val log = GymLog(context)
        val start = log.running() ?: return
        if (log.checked(start)) return
        log.markChecked(start)
        GymCheck.notify(context)
    }
}
