package com.wakesteps.ui

import android.content.Context
import com.wakesteps.ActivityRules
import com.wakesteps.ActivityStore
import com.wakesteps.ActivityTrend
import com.wakesteps.ActivityWeek
import com.wakesteps.GymLog
import com.wakesteps.GymSession
import com.wakesteps.RecentActivity
import com.wakesteps.WakeRepository
import com.wakesteps.WakeStore
import com.wakesteps.loadActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class ExerciseUi(
    val running: Instant?,
    val week: ActivityWeek,
    val trend: ActivityTrend,
    /** ホームに出す直近7日の合計。 */
    val recent: RecentActivity,
    val sessions: List<GymSession>,
    /** Health Connect から歩数を読めたか。読めなければ散歩の分は0のまま。 */
    val stepsAvailable: Boolean
)

/**
 * 運動タブの表示に使う値を集める。歩行の活動分は確定した日をキャッシュし、
 * まだない日と今日だけ Health Connect の1分ごとの歩数から数える。
 */
suspend fun loadExercise(context: Context, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): ExerciseUi =
    withContext(Dispatchers.IO) {
        val store = ActivityStore(context)
        val wakeStore = WakeStore(context)
        val snapshot = loadActivity(context, today, zone)
        val (from, running, sessions, walk) = snapshot
        val monday = ActivityRules.monday(today)
        val firstDate = wakeStore.firstDate
        val firstMonday = ActivityRules.monday(firstDate ?: today)

        fun weekOf(start: LocalDate, last: LocalDate) = (0..6).map { start.plusDays(it.toLong()) }.filter { it <= last }
            .map { ActivityRules.day(it, walk[it] ?: 0, sessions, zone) }

        val mode = store.mode(monday)
        val week = ActivityWeek(monday, mode, mode.range(ActivityRules.WEEKLY_TARGET), weekOf(monday, today), store.plan)

        val records = WakeRepository(context).dailyRecords().associateBy { it.date }
        val pastMondays = (4 downTo 1).map { monday.minusWeeks(it.toLong()) }.filter { it >= firstMonday }
        val totals = pastMondays.map { m -> weekOf(m, m.plusDays(6)).sumOf { it.total } }
        val sleepiness = pastMondays.map { m -> (0..6).mapNotNull { records[m.plusDays(it.toLong())]?.sleepiness } }

        val last7 = (6 downTo 0).map { today.minusDays(it.toLong()) }.map { ActivityRules.day(it, walk[it] ?: 0, sessions, zone) }
        val stepsMissing = last7.any { it.date >= from && it.date !in walk }
        val recent = ActivityRules.recent(last7, today, week.range, firstDate).copy(stepsMissing = stepsMissing)
        wakeStore.locked {
            if (sessions == GymLog(context).sessions() && mode == store.mode(monday)) {
                store.saveRecent(today, recent)
            }
        }

        ExerciseUi(running, week, ActivityRules.trend(totals, sleepiness), recent, sessions, today in walk)
    }
