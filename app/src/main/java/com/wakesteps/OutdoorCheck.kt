package com.wakesteps

import android.content.Context
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * 起床の歩数に達した後の判定。AlarmManager から数分おきに呼ばれる。
 * - 15分後に歩数がほぼゼロなら二度寝と見なして再び鳴らす。動いていれば外へ促す通知を1回出す。
 * - 外歩きの目標に達したら、60分以内なら成功、それ以降の正午までならリカバリー散歩として記録する。
 * - 60分を過ぎたら「正午までなら取り返せる」と1回伝え、正午で打ち切る。
 */
internal object OutdoorCheck {
    private const val CHECK_MIN = 5L
    private const val RECOVERY_CHECK_MIN = 10L
    private const val SECOND_SLEEP_AFTER_MIN = 15
    private const val SECOND_SLEEP_STEPS = 20L

    suspend fun run(context: Context) {
        val store = WakeStore(context)
        val schedule = AlarmSchedule(context)
        val phase = store.locked { store.outdoorPhase } ?: return
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val deadline = phase.date.atTime(RECOVERY_DEADLINE).atZone(zone).toInstant()
        val windowEnd = phase.since.plus(Duration.ofMinutes(OUTDOOR_WINDOW_MIN))
        val perMinute = healthClient(context)?.stepsPerMinute(phase.since, minOf(now, deadline))
        if (perMinute == null) {
            if (now >= deadline) store.finishOutdoor(phase.date, null, 0, false)
            else schedule.scheduleOutdoorCheck(now.plus(Duration.ofMinutes(CHECK_MIN)))
            return
        }

        val minutes = OutdoorWalk.minutes(perMinute)
        OutdoorWalk.reachedIndex(perMinute, phase.target)?.let { index ->
            val reachedAt = phase.since.plus(Duration.ofMinutes(index + 1L))
            val success = isSuccessfulDay(phase.scheduled, phase.since, reachedAt)
            store.finishOutdoor(phase.date, reachedAt, minutes, success)
            val repository = WakeRepository(context)
            val yesterday = repository.lastSevenDays()[phase.date.minusDays(1)]
            val comeback = yesterday == DayStatus.FAILURE || yesterday == DayStatus.PROTECTED
            notifyCoach(context, COACH_NOTIFICATION, Coach.outdoorText(success, comeback, repository.streak))
            WakeSync.request(context)
            return
        }

        if (!phase.sleepChecked && perMinute.size >= SECOND_SLEEP_AFTER_MIN) {
            store.markOutdoor("outdoor_sleep_checked")
            // 画面を使っている最中なら起きている。歩数が少なくても二度寝とは見なさない。
            val awake = context.getSystemService(android.os.PowerManager::class.java).isInteractive
            if (!awake && perMinute.take(SECOND_SLEEP_AFTER_MIN).sum() < SECOND_SLEEP_STEPS && now < deadline) {
                val session = store.rewake(System.currentTimeMillis()) ?: return
                schedule.remindAfter(session, session.interval * 60_000L)
                WakeService.refresh(context, session.id, firstRing = true)
                return
            }
            if (!phase.nudged) {
                store.markOutdoor("outdoor_nudged")
                notifyCoach(context, COACH_NOTIFICATION, Coach.nudgeText(phase.target))
            }
        }

        if (now >= deadline) {
            store.finishOutdoor(phase.date, null, minutes, false)
            WakeSync.request(context)
            return
        }
        if (now >= windowEnd && !phase.missNotified) {
            store.markOutdoor("outdoor_miss_notified")
            val repository = WakeRepository(context)
            notifyCoach(context, COACH_NOTIFICATION,
                Coach.missedText(repository.streak, repository.remainingProtections, phase.target))
        }
        val step = if (now < windowEnd) CHECK_MIN else RECOVERY_CHECK_MIN
        schedule.scheduleOutdoorCheck(minOf(now.plus(Duration.ofMinutes(step)), deadline))
    }

    /** 正午の確認。外歩きの判定中ならそれを締め、判定のなかった日はリカバリー散歩の有無だけを記録する。 */
    suspend fun noon(context: Context) {
        val store = WakeStore(context)
        if (store.locked { store.outdoorPhase } != null) return run(context)
        val settings = store.settings
        if (!settings.enabled) return
        val zone = ZoneId.systemDefault()
        val today = Instant.now().atZone(zone).toLocalDate()
        val record = store.locked { store.records[today] }
        if (record?.success == true || record?.recoveryWalk != null) return
        val wake = record?.scheduledWake ?: settings.wakeTime(today)
        val start = today.atTime(wake).atZone(zone).toInstant()
        val end = today.atTime(RECOVERY_DEADLINE).atZone(zone).toInstant()
        val perMinute = healthClient(context)?.stepsPerMinute(start, end) ?: return
        val recovered = OutdoorWalk.reachedIndex(perMinute, settings.outdoorMin) != null
        store.recordRecovery(today, wake, OutdoorWalk.minutes(perMinute), recovered)
        if (recovered) {
            notifyCoach(context, COACH_NOTIFICATION, Coach.outdoorText(false, false, WakeRepository(context).streak))
        }
        WakeSync.request(context)
    }
}
