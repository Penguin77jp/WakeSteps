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
 * 「使っている」は、画面が点いていてロックを解除している状態。使用状況の記録から、画面のオン・オフと
 * ロック・解除の時刻だけを読んで推定する。
 * ロックを解除せずに時計や通知を見ただけの時間は数えない。流したままの動画は画面が消えるまで数える。
 * 再生中にロックしたら、音が続いてもロックした時刻で終わる。画面を点けたまま眠ると、遅めの時刻になる。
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

    /** [record] の日の前夜に最後に使った時刻。読めない、または2時間以上使わない区間がなければ null。 */
    fun lastNightUse(context: Context, record: DayRecord, zone: ZoneId = ZoneId.systemDefault()): Instant? {
        if (!granted(context)) return null
        val (start, end) = window(record, zone) ?: return null
        val events = mutableListOf<Pair<Long, Int>>()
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
                UsageEvents.Event.SCREEN_INTERACTIVE, UsageEvents.Event.SCREEN_NON_INTERACTIVE,
                UsageEvents.Event.KEYGUARD_SHOWN, UsageEvents.Event.KEYGUARD_HIDDEN ->
                    events += event.timeStamp to event.eventType
            }
        }
        return sleepGapStart(inUseChanges(events), end.toEpochMilli(), MIN_SLEEP.toMillis())?.let(Instant::ofEpochMilli)
    }

    /**
     * 時刻順の使用状況の出来事（時刻と [UsageEvents.Event] の種類）を、「使っている」の切り替わり
     * （始まりは true、終わりは false）に直す。画面とロックは別々に追うので、解除と画面オンはどちらが先でもよい。
     * ロックの画面は消灯より少し遅れて出ることが多いが、その場合の終わりは消灯の時刻になる。
     *
     * 最初の出来事より前の状態は、最初の出来事の逆とする。ロックの出来事が1つもない端末（ロックなし）は、
     * 解除したままとして画面のオン・オフだけで判定する。
     */
    fun inUseChanges(events: List<Pair<Long, Int>>): List<Pair<Long, Boolean>> {
        var screenOn = events.firstOrNull {
            it.second == UsageEvents.Event.SCREEN_INTERACTIVE || it.second == UsageEvents.Event.SCREEN_NON_INTERACTIVE
        }?.second != UsageEvents.Event.SCREEN_INTERACTIVE
        var locked = events.firstOrNull {
            it.second == UsageEvents.Event.KEYGUARD_SHOWN || it.second == UsageEvents.Event.KEYGUARD_HIDDEN
        }?.second == UsageEvents.Event.KEYGUARD_HIDDEN
        var inUse = screenOn && !locked
        val changes = mutableListOf<Pair<Long, Boolean>>()
        for ((time, type) in events) {
            when (type) {
                UsageEvents.Event.SCREEN_INTERACTIVE -> screenOn = true
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> screenOn = false
                UsageEvents.Event.KEYGUARD_SHOWN -> locked = true
                UsageEvents.Event.KEYGUARD_HIDDEN -> locked = false
            }
            if (inUse != (screenOn && !locked)) {
                inUse = !inUse
                changes += time to inUse
            }
        }
        return changes
    }

    /**
     * 使い始め（true）と使い終わり（false）の並びから、最も長い使っていない区間の始まりを返す。
     * 区間の終わりは次の使い始めか [end]。最初の使い終わりより前の区間は始まりが分からないので数えない。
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
     * 直近7日の記録のうち、夜の最終利用時刻が空欄の日を補う。記録済みの値は変えない。
     */
    fun backfill(context: Context) {
        val zone = ZoneId.systemDefault()
        val store = WakeStore(context)
        val today = java.time.LocalDate.now()
        store.locked {
            val records = store.records.toMutableMap()
            var changed = false
            for ((date, record) in records) {
                if (date < today.minusDays(6) || record.source != "app" || record.phoneLastUse != null) continue
                val last = lastNightUse(context, record, zone) ?: continue
                records[date] = record.copy(phoneLastUse = last)
                changed = true
            }
            if (changed) store.saveRecords(records.values)
        }
    }
}
