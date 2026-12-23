package com.wakesteps

import android.content.Context
import android.os.PowerManager
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 起床（玄関のコードを読んだか、歩数で終えた）の後の判定。AlarmManager から呼ばれる。
 * 最初の起床から30分は1分おき、それ以降は5分おき（正午まで）。
 * - 外歩きの目標に達したら、予定時刻から90分以内なら成功、それ以降の正午までならリカバリー散歩として記録する。
 * - 起床から15分たったら、外へ促す通知を1日1回だけ出す（二度寝の確認中は出さない）。
 * - 画面が消えたまま直近10分の歩数が5歩未満なら二度寝を疑い、優しい確認を出す（[MorningFlow]）。外歩き達成か正午まで何度でも。
 * - 予定時刻から90分を過ぎたら「正午までなら取り返せる」と1日1回伝え、正午で打ち切る。
 */
internal object OutdoorCheck {
    private const val NUDGE_AFTER_MIN = 15

    suspend fun run(context: Context) {
        val store = WakeStore(context)
        val schedule = AlarmSchedule(context)
        val phase = store.locked { store.outdoorPhase } ?: return
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val deadline = phase.date.atTime(RECOVERY_DEADLINE).atZone(zone).toInstant()
        val windowEnd = successDeadline(phase.scheduled)
        // 歩数の読み取りが時間切れになっても見守りが途切れないよう、次の確認を先に予約する。
        val strict = SleepWatch.strictNow(phase, now)
        if (now < deadline) {
            schedule.scheduleOutdoorCheck(minOf(now.plus(Duration.ofMinutes(SleepWatch.checkMin(strict))), deadline), strict)
        }
        val client = healthClient(context)
        val perMinute = client?.stepsPerMinute(phase.countFrom, minOf(now, deadline))
        if (perMinute == null) {
            if (now >= deadline) {
                store.finishOutdoor(phase.date, null, 0, false)
                MorningFlow.end(context)
            }
            return
        }

        val result = judgeOutdoor(phase.scheduled, phase.countFrom, perMinute, phase.target)
        val minutes = result.minutes
        store.saveOutdoorMinutes(phase.date, minutes)
        store.walkingUntil = if (OutdoorWalk.recentlyWalking(perMinute)) now.plus(Duration.ofMinutes(SleepWatch.CHECK_MIN + 1)) else null
        if (result.reachedAt != null) {
            val saved = store.finishOutdoor(phase.date, result.reachedAt, minutes, result.success)
            MorningFlow.end(context)
            if (saved) notifyWalk(context, phase.date, result.success)
            WakeSync.request(context)
            return
        }

        if (now >= deadline) {
            store.finishOutdoor(phase.date, null, minutes, false)
            MorningFlow.end(context)
            WakeSync.request(context)
            return
        }
        WidgetUpdater.update(context)

        // 第2段階が動かないまま残った確認は片付ける。残すと次の二度寝に気づけない。
        store.confirm?.let { if (now.toEpochMilli() > it.fireAt + 120_000L) MorningFlow.discard(context) }
        val confirming = store.confirm != null
        if (!confirming) {
            // 起床が済んだあと（半覚醒）は10分、洗顔まで済んだ支度中は15分の窓で静止を見る。
            val stage = MorningRoutine.stage(true, MorningStep.FACE in store.checklist, false)
            val window = SleepWatch.windowMin(strict, MorningRoutine.windowMin(stage))
            val steps = client?.stepsBetween(now.minus(Duration.ofMinutes(window)), now)
            val awake = context.getSystemService(PowerManager::class.java).isInteractive
            val origin = SleepWatch.origin(phase.since, phase.lastWake, store.activityAt)
            if (SleepWatch.still(origin, now, window, steps, awake, store.awakeUntil, strict)) {
                MorningFlow.beginGentle(context, now)
                return
            }
            // 布団でスマホ：音は鳴らさず、朝のTODOをもう一度出すだけ。
            if (SleepWatch.phoneInBed(origin, now, window, steps, awake, store.awakeUntil, strict)) MorningLauncher.tryShow(context, again = true)
        }
        if (!confirming && !phase.nudged && Duration.between(phase.since, now).toMinutes() >= NUDGE_AFTER_MIN) {
            store.markOutdoor("nudged_date")
            notifyCoach(context, COACH_NOTIFICATION, Coach.nudgeText(phase.target))
        }
        if (now > windowEnd && !phase.missNotified) {
            store.markOutdoor("miss_notified_date")
            val repository = WakeRepository(context)
            notifyCoach(context, COACH_NOTIFICATION,
                Coach.missedText(repository.streak, repository.remainingProtections, phase.target))
        }
    }

    /** 外を歩けたときの声かけ。 */
    private fun notifyWalk(context: Context, date: LocalDate, success: Boolean) {
        val repository = WakeRepository(context)
        val yesterday = repository.lastSevenDays()[date.minusDays(1)]
        val comeback = yesterday == DayStatus.FAILURE || yesterday == DayStatus.PROTECTED
        notifyCoach(context, COACH_NOTIFICATION, Coach.outdoorText(success, comeback, repository.streak, repository.protects(date)))
    }

    /** 正午の見直し：起床時刻の自動調整、スマホの目標、二度寝の自己申告。 */
    private fun noonReview(context: Context) {
        PhoneUsage.backfill(context)
        SleepLog(context).finalizeNights()
        val repository = WakeRepository(context)
        repository.noonReview()?.let { notifyCoach(context, ADVANCE_NOTIFICATION, Coach.advancedText(it)) }
        val store = WakeStore(context)
        val today = java.time.LocalDate.now()
        val record = store.locked { store.records[today] }
        if (store.sleptAskedDate != today.toString() && SelfReport.due(record, today, java.time.LocalDateTime.now())) {
            store.sleptAskedDate = today.toString()
            notifySleptAgain(context, today)
        }
    }

    /**
     * 正午の処理。先に朝の覚醒セッションを締め（鳴っているアラームや外歩きの判定を終え、リカバリー散歩を記録する）、
     * そのあとで見直しを行う。どちらかが遅れても失敗しても、もう一方は必ず実行する。
     */
    suspend fun noon(context: Context) {
        try {
            closeMorning(context)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("OutdoorCheck", "noon: closing the morning failed", e)
        } finally {
            // 時間切れで中断されたときも、ここは通常の（中断されない）処理として走る。
            try {
                noonReview(context)
            } catch (e: Exception) {
                android.util.Log.w("OutdoorCheck", "noon: review failed", e)
            }
        }
    }

    /**
     * 外歩きの判定中ならそれを締める。判定がなくてもアラームが鳴った日は、起床が済んでいなくても同じ条件で判定する。
     * 鳴らなかった日はリカバリー散歩の有無だけを記録し、休みの日は何も書かない。
     */
    private suspend fun closeMorning(context: Context) {
        val store = WakeStore(context)
        if (store.locked { store.outdoorPhase } != null) return run(context)
        // アラームが鳴っている途中（まだ起床が済んでいない）でも、正午で朝の覚醒セッションは全部終える。
        if (store.session != null) {
            store.clearSession()
            val schedule = AlarmSchedule(context)
            schedule.cancelReminder()
            schedule.cancelOutdoorCheck()
            context.stopService(android.content.Intent(context, WakeService::class.java))
            MorningFlow.end(context)
        }
        val settings = store.settings
        if (!settings.enabled) return
        val zone = ZoneId.systemDefault()
        val today = Instant.now().atZone(zone).toLocalDate()
        val record = store.locked { store.records[today] }
        if (record?.wakeMethod == WakeMethod.REST || record?.success == true || record?.recoveryWalk != null) return
        val wake = record?.scheduledWake ?: settings.wakeTime(today)
        val scheduled = today.atTime(wake).atZone(zone).toInstant()
        val alarmStartedAt = record?.alarmStartedAt
        val start = alarmStartedAt ?: scheduled
        val end = today.atTime(RECOVERY_DEADLINE).atZone(zone).toInstant()
        val perMinute = healthClient(context)?.stepsPerMinute(start, end) ?: return
        val result = judgeOutdoor(scheduled, start, perMinute, settings.outdoorMin)
        if (alarmStartedAt != null) {
            val saved = store.finishOutdoor(today, result.reachedAt, result.minutes, result.success)
            if (saved && result.reachedAt != null) notifyWalk(context, today, result.success)
        } else {
            store.recordRecovery(today, wake, result.minutes, result.reachedAt != null)
            if (result.reachedAt != null) notifyWalk(context, today, false)
        }
        WakeSync.request(context)
    }
}
