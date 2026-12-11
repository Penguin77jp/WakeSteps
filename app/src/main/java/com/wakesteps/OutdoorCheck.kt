package com.wakesteps

import android.content.Context
import android.os.PowerManager
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * 起床の歩数に達した後の判定。AlarmManager から5分おきに呼ばれる（60分を過ぎても同じ間隔）。
 * - 外歩きの目標に達したら、60分以内なら成功、それ以降の正午までならリカバリー散歩として記録する。
 * - 起床から15分たったら、外へ促す通知を1日1回だけ出す（二度寝の確認中は出さない）。
 * - 画面が消えたまま直近10分の歩数が5歩未満なら二度寝を疑い、優しい確認を出す（[MorningFlow]）。外歩き達成か正午まで何度でも。
 * - 60分を過ぎたら「正午までなら取り返せる」と1日1回伝え、正午で打ち切る。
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
        val windowEnd = phase.since.plus(Duration.ofMinutes(OUTDOOR_WINDOW_MIN))
        // 歩数の読み取りが時間切れになっても見守りが途切れないよう、次の確認を先に予約する。
        if (now < deadline) schedule.scheduleOutdoorCheck(minOf(now.plus(Duration.ofMinutes(SleepWatch.CHECK_MIN)), deadline))
        val client = healthClient(context)
        val perMinute = client?.stepsPerMinute(phase.since, minOf(now, deadline))
        if (perMinute == null) {
            if (now >= deadline) {
                store.finishOutdoor(phase.date, null, 0, false)
                MorningFlow.end(context)
            }
            return
        }

        val minutes = OutdoorWalk.minutes(perMinute)
        store.saveOutdoorMinutes(phase.date, minutes)
        store.walkingUntil = if (OutdoorWalk.recentlyWalking(perMinute)) now.plus(Duration.ofMinutes(SleepWatch.CHECK_MIN + 1)) else null
        OutdoorWalk.reachedIndex(perMinute, phase.target)?.let { index ->
            val reachedAt = phase.since.plus(Duration.ofMinutes(index + 1L))
            val success = isSuccessfulDay(phase.scheduled, phase.since, reachedAt)
            store.finishOutdoor(phase.date, reachedAt, minutes, success)
            MorningFlow.end(context)
            val repository = WakeRepository(context)
            val yesterday = repository.lastSevenDays()[phase.date.minusDays(1)]
            val comeback = yesterday == DayStatus.FAILURE || yesterday == DayStatus.PROTECTED
            notifyCoach(context, COACH_NOTIFICATION, Coach.outdoorText(success, comeback, repository.streak))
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
            // 起床の歩数に届いたあと（半覚醒）は10分、洗顔まで済んだ支度中は15分の窓で静止を見る。
            val stage = MorningRoutine.stage(true, MorningStep.FACE in store.checklist, false)
            val window = MorningRoutine.windowMin(stage)
            val steps = client?.stepsBetween(now.minus(Duration.ofMinutes(window)), now)
            val awake = context.getSystemService(PowerManager::class.java).isInteractive
            val origin = SleepWatch.origin(phase.since, phase.lastWake)
            if (SleepWatch.still(origin, now, window, steps, awake, store.awakeUntil)) {
                MorningFlow.beginGentle(context, now)
                return
            }
            // 布団でスマホ：音は鳴らさず、朝のTODOをもう一度出すだけ。
            if (SleepWatch.phoneInBed(origin, now, window, steps, awake, store.awakeUntil)) MorningLauncher.tryShow(context, again = true)
        }
        if (!confirming && !phase.nudged && perMinute.size >= NUDGE_AFTER_MIN) {
            store.markOutdoor("nudged_date")
            notifyCoach(context, COACH_NOTIFICATION, Coach.nudgeText(phase.target))
        }
        if (now >= windowEnd && !phase.missNotified) {
            store.markOutdoor("miss_notified_date")
            val repository = WakeRepository(context)
            notifyCoach(context, COACH_NOTIFICATION,
                Coach.missedText(repository.streak, repository.remainingProtections, phase.target))
        }
    }

    /** 正午の確認。外歩きの判定中ならそれを締め、判定のなかった日はリカバリー散歩の有無だけを記録する。 */
    suspend fun noon(context: Context) {
        val store = WakeStore(context)
        if (store.locked { store.outdoorPhase } != null) return run(context)
        // アラームが鳴っている途中（まだ起床の歩数に届いていない）でも、正午で朝の覚醒セッションは全部終える。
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
