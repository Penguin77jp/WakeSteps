package com.wakesteps

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * 夜に最後にスマホを使った時刻。睡眠を記録する機器がなくても「何時まで起きていたか」の目安になる。
 * 前日18:00から朝のアラームまでのあいだで、一番長く使っていなかった区間の始まりを使う。
 *
 * ユーザー補助（[TouchWatchService]）がその夜ずっと動いていれば、操作した時刻（[TouchLog]）で判定する。
 * 時計を見ただけ、通知で光っただけ、動画を流したまま寝た、といった「点いているが触っていない」時間を除ける。
 * 動いていなかった夜は、使用状況の画面のオン・オフで推定する。
 */
internal object PhoneUsage {
    private val EVENING: LocalTime = LocalTime.of(18, 0)
    private val MIN_SLEEP: Duration = Duration.ofHours(2)

    val supported: Boolean get() = Build.VERSION.SDK_INT >= 28

    fun granted(context: Context): Boolean {
        if (!supported) return false
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** 前夜の判定に使う区間（前日18:00〜アラーム）。まだ来ていない、または読めなければ null。 */
    private fun window(record: DayRecord, zone: ZoneId): Pair<Instant, Instant>? {
        val start = record.date.minusDays(1).atTime(EVENING).atZone(zone).toInstant()
        val end = record.alarmStartedAt
            ?: record.scheduledWake?.let { record.date.atTime(it).atZone(zone).toInstant() }
            ?: return null
        return (start to end).takeIf { end > start && end <= Instant.now() }
    }

    /** 操作の記録でその夜を判定できるなら、その結果（使わなかった夜は null を包む）。判定できなければ null。 */
    private fun touchUse(touches: TouchLog.Entries, record: DayRecord, zone: ZoneId): Result<Instant?>? {
        val (start, end) = window(record, zone) ?: return null
        if (!TouchLog.covered(touches.marks, start.toEpochMilli(), end.toEpochMilli())) return null
        return Result.success(
            TouchLog.lastTouchBeforeSleep(touches.touches, start.toEpochMilli(), end.toEpochMilli(), MIN_SLEEP.toMillis())
                ?.let(Instant::ofEpochMilli)
        )
    }

    /** [record] の日の前夜に最後に使った時刻。読めない、または2時間以上の消灯がなければ null。 */
    fun lastNightUse(context: Context, record: DayRecord, zone: ZoneId = ZoneId.systemDefault()): Instant? {
        touchUse(TouchLog.read(context), record, zone)?.let { return it.getOrNull() }
        return screenUse(context, record, zone)
    }

    /** 画面のオン・オフから推定する（ユーザー補助が動いていなかった夜）。 */
    private fun screenUse(context: Context, record: DayRecord, zone: ZoneId): Instant? {
        if (!granted(context)) return null
        val (start, end) = window(record, zone) ?: return null
        val events = mutableListOf<Pair<Long, Boolean>>()
        val usage = context.getSystemService(UsageStatsManager::class.java)
        val query = try {
            usage.queryEvents(start.toEpochMilli(), end.toEpochMilli())
        } catch (_: SecurityException) {
            return null
        } ?: return null
        val event = UsageEvents.Event()
        while (query.hasNextEvent()) {
            query.getNextEvent(event)
            when (event.eventType) {
                UsageEvents.Event.SCREEN_INTERACTIVE -> events += event.timeStamp to true
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> events += event.timeStamp to false
            }
        }
        return sleepGapStart(events, end.toEpochMilli(), MIN_SLEEP.toMillis())?.let(Instant::ofEpochMilli)
    }

    /**
     * 画面のオン（true）とオフ（false）の並びから、最も長い消灯区間の始まりを返す。
     * 区間の終わりは次のオンか [end]。最初のオンより前の区間は始まりが分からないので数えない。
     */
    fun sleepGapStart(events: List<Pair<Long, Boolean>>, end: Long, minGap: Long): Long? {
        var best: Long? = null
        var bestLength = 0L
        var offSince: Long? = null
        for ((time, on) in events.sortedBy { it.first }) {
            if (!on) {
                if (offSince == null) offSince = time
            } else {
                offSince?.let { if (time - it > bestLength) { bestLength = time - it; best = it } }
                offSince = null
            }
        }
        offSince?.let { if (end - it > bestLength) { bestLength = end - it; best = it } }
        return best.takeIf { bestLength >= minGap }
    }

    /**
     * 直近7日の記録に夜の最終利用時刻を入れる。操作の記録で判定できる夜は毎回その値に置き換える
     * （画面のオン・オフで先に入れた推定を正す）。それ以外は空欄の日だけ補う。
     */
    fun backfill(context: Context) {
        val zone = ZoneId.systemDefault()
        val touches = TouchLog.read(context)
        val store = WakeStore(context)
        val today = java.time.LocalDate.now()
        store.locked {
            val records = store.records.toMutableMap()
            var changed = false
            for ((date, record) in records) {
                if (date < today.minusDays(6) || record.source != "app") continue
                val last = touchUse(touches, record, zone)?.getOrNull()
                    ?: if (record.phoneLastUse == null) screenUse(context, record, zone) else null
                if (last == null || last == record.phoneLastUse) continue
                records[date] = record.copy(phoneLastUse = last)
                changed = true
            }
            if (changed) store.saveRecords(records.values)
        }
    }
}
