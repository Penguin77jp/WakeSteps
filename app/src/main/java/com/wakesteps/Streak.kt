package com.wakesteps

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId

enum class DayStatus { SUCCESS, PROTECTED, FAILURE, REST, FUTURE }

data class DayRecord(
    val date: LocalDate,
    val source: String = "app",
    val scheduledWake: LocalTime? = null,
    val alarmStartedAt: Instant? = null,
    val goalReachedAt: Instant? = null,
    val minutesToGoal: Long? = null,
    val ringCount: Int? = null,
    val stepGoal: Int? = null,
    val steps60min: Long? = null,
    val sleepiness: Int? = null,
    val sleepStart: Instant? = null,
    val sleepEnd: Instant? = null,
    val success: Boolean? = null,
    val freezeUsed: Boolean? = null,
    val streak: Int? = null,
    /** 外歩きの目標（連続歩行の合計分数）に達した時刻。 */
    val outdoorReachedAt: Instant? = null,
    /** 判定窓で数えた連続歩行の合計分数。 */
    val outdoorMinutes: Int? = null,
    /** 起床後に歩数が止まり、二度寝チェックで再び鳴らした回数。 */
    val secondSleepAlarms: Int? = null,
    /** 失敗した日に正午までに外歩きの目標を満たしたか。保護を使う条件になる。 */
    val recoveryWalk: Boolean? = null,
    /** 前夜に最後にスマホを使った時刻（使用状況へのアクセスを許可したときだけ）。 */
    val phoneLastUse: Instant? = null,
    /** 起床の終わり方（qr / fallback / rest）。過去の記録は空で、歩数で終えたものとして扱う。 */
    val wakeMethod: String? = null,
    /** 正午以降の自己申告：もう一度寝たか。 */
    val sleptAgain: Boolean? = null
)

data class StreakDay(val status: DayStatus, val streak: Int)
data class StreakResult(val streak: Int, val remainingProtections: Int, val days: Map<LocalDate, StreakDay>)

/** 起床の自動調整で「安定して起きている」とみなすか。達成の条件ではない（達成は [isSuccessfulDay]）。 */
internal fun reachedInTime(scheduled: Instant, reached: Instant): Boolean =
    reached >= scheduled && reached <= scheduled.plus(Duration.ofMinutes(STEADY_WAKE_MIN))

/** 成功日：予定時刻から [SUCCESS_WINDOW_MIN] 分以内に、外歩きの目標を満たした。起床の時刻は問わない。 */
internal fun isSuccessfulDay(scheduled: Instant, outdoorAt: Instant?): Boolean =
    outdoorAt != null && outdoorAt >= scheduled && outdoorAt <= successDeadline(scheduled)

/** 外歩きの判定の結果。[reachedAt] は目標の分数に達した時刻（未達は null）。 */
internal data class OutdoorResult(val reachedAt: Instant?, val minutes: Int, val success: Boolean)

/** [countFrom]（アラームの開始）から1分刻みの歩数 [perMinute] を数えて判定する。起床の時刻は使わない。 */
internal fun judgeOutdoor(scheduled: Instant, countFrom: Instant, perMinute: List<Long>, target: Int): OutdoorResult {
    val reachedAt = OutdoorWalk.reachedIndex(perMinute, target)?.let { countFrom.plus(Duration.ofMinutes(it + 1L)) }
    return OutdoorResult(reachedAt, OutdoorWalk.minutes(perMinute), isSuccessfulDay(scheduled, reachedAt))
}

/** 達成の締め切り（この時刻ちょうどまで達成）。正午の締めは [RECOVERY_DEADLINE] が別に持つ。 */
internal fun successDeadline(scheduled: Instant): Instant = scheduled.plus(Duration.ofMinutes(SUCCESS_WINDOW_MIN))

/** 達成の締め切りを過ぎたか。起床が済んでいないときの文面を切り替える。 */
internal fun pastSuccessDeadline(date: LocalDate, scheduledWake: LocalTime, zone: ZoneId, now: Instant): Boolean =
    now > successDeadline(date.atTime(scheduledWake).atZone(zone).toInstant())

/** 画面に見せる締め切り。正午より後なら正午。過ぎていれば null。 */
internal fun openDeadline(date: LocalDate, scheduled: Instant, zone: ZoneId, now: Instant): Instant? =
    minOf(successDeadline(scheduled), date.atTime(RECOVERY_DEADLINE).atZone(zone).toInstant()).takeIf { now <= it }

/** 達成になる外歩きの締め切り（予定時刻からの分数）。 */
internal const val SUCCESS_WINDOW_MIN = 90L
/** 起床の自動調整で、安定して起きているとみなす幅（予定時刻からの分数）。 */
internal const val STEADY_WAKE_MIN = 30L
internal val RECOVERY_DEADLINE: LocalTime = LocalTime.NOON

/** 達成にならなかった理由。 */
internal enum class MissReason { SHORT_WALK, LATE_WALK }

/**
 * その日が達成にならなかった理由。朝の判定が締まった日（リカバリー散歩の有無が決まった日）だけ返す。
 * 達成した日、休みの日、アラームが鳴らなかった日、まだ判定中の日は null。
 */
internal fun missReason(record: DayRecord, zone: ZoneId): MissReason? {
    if (record.source != "app" || record.success == true || record.wakeMethod == WakeMethod.REST) return null
    if (record.alarmStartedAt == null || record.recoveryWalk == null) return null
    val scheduled = record.scheduledWake?.let { record.date.atTime(it).atZone(zone).toInstant() }
    val outdoor = record.outdoorReachedAt
    if (scheduled != null && outdoor != null && outdoor > successDeadline(scheduled)) return MissReason.LATE_WALK
    return MissReason.SHORT_WALK.takeIf { !record.recoveryWalk }
}

/**
 * 1分ごとの歩数から「外を歩いた」分数を数える。
 * 家の中の移動は細切れなので、1分 [WALKING_STEPS] 歩以上が [MIN_RUN] 分以上続いた区間だけを数える。
 */
object OutdoorWalk {
    const val WALKING_STEPS = 80L
    const val MIN_RUN = 3

    fun minutes(perMinute: List<Long>): Int = runs(perMinute).sumOf { it.last - it.first + 1 }

    /** 合計が [target] 分に達した分の添字（0始まり）。達していなければ null。 */
    fun reachedIndex(perMinute: List<Long>, target: Int): Int? {
        var total = 0
        for (run in runs(perMinute)) for (index in run) {
            total++
            if (total >= target) return index
        }
        return null
    }

    /** 直近3分がすべて歩行（1分 [WALKING_STEPS] 歩以上）なら、いま歩いている。 */
    fun recentlyWalking(perMinute: List<Long>): Boolean =
        perMinute.size >= 3 && perMinute.takeLast(3).all { it >= WALKING_STEPS }

    /** 最初に [MIN_RUN] 分続けて歩き終えた分の添字。まだなければ null。 */
    fun firstRun(perMinute: List<Long>): Int? = runs(perMinute).firstOrNull()?.let { it.first + MIN_RUN - 1 }

    /** 最後に [MIN_RUN] 分以上続けて歩いた区間の、終わりの分の添字。なければ null。 */
    fun lastRun(perMinute: List<Long>): Int? = runs(perMinute).lastOrNull()?.last

    /** [MIN_RUN] 分続けて歩くまでの進み（分）。途切れたら、次に歩き始めた分から数え直す。 */
    fun progress(perMinute: List<Long>): Int =
        if (firstRun(perMinute) != null) MIN_RUN else runs(perMinute, 1).lastOrNull()?.count() ?: 0

    private fun runs(perMinute: List<Long>, least: Int = MIN_RUN): List<IntRange> {
        val result = mutableListOf<IntRange>()
        var start = -1
        for (index in 0..perMinute.size) {
            val walking = index < perMinute.size && perMinute[index] >= WALKING_STEPS
            if (walking && start < 0) start = index
            if (!walking && start >= 0) {
                if (index - start >= least) result += start until index
                start = -1
            }
        }
        return result
    }
}

object StreakCalculator {
    fun calculate(
        firstDate: LocalDate,
        today: LocalDate,
        records: Map<LocalDate, DayRecord>,
        todayClosed: Boolean = false,
        enabledOn: (LocalDate) -> Boolean
    ): StreakResult {
        var streak = 0
        var month = YearMonth.from(firstDate)
        var used = 0
        val days = linkedMapOf<LocalDate, StreakDay>()
        var date = firstDate
        while (date <= today) {
            val dateMonth = YearMonth.from(date)
            if (dateMonth != month) {
                month = dateMonth
                used = 0
            }
            val record = records[date]?.takeIf { it.source == "app" }
            val status = when {
                record?.wakeMethod == WakeMethod.REST -> DayStatus.REST
                record?.success == true -> {
                    streak++
                    DayStatus.SUCCESS
                }
                record?.alarmStartedAt == null && !enabledOn(date) -> DayStatus.REST
                date == today && !todayClosed -> DayStatus.FUTURE
                streak > 0 && used < 2 && record?.recoveryWalk == true -> {
                    used++
                    DayStatus.PROTECTED
                }
                else -> {
                    streak = 0
                    DayStatus.FAILURE
                }
            }
            days[date] = StreakDay(status, streak)
            date = date.plusDays(1)
        }
        return StreakResult(streak, 2 - used, days)
    }
}
