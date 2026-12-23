package com.wakesteps

import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * シートの log タブの1行。管理できる量に絞った21列だけを、夜から翌日へ時間の順に並べて送る。
 * 端末の保存形式（[DayRecord.toJson]）とは別に作る。時刻は端末の現地時刻の HH:mm。
 */
internal object SheetLog {
    val COLUMNS = listOf(
        "date", "stop_plan", "stop_pressed", "extensions", "phone_last_use", "asleep_at", "asleep_source", "sleep_min",
        "scheduled_wake", "goal_reached_at", "wake_method", "second_sleep_alarms", "slept_again", "sleepiness",
        "outdoor_minutes", "success", "recovery_walk", "streak", "active_min", "gym_min", "week_mode"
    )

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

    private fun clock(time: Instant?, zone: ZoneId): Any = time?.atZone(zone)?.format(CLOCK) ?: JSONObject.NULL

    /** 過去の記録は起床の方法を持たない。起床の時刻があれば、歩数で終えたものとして出す。 */
    fun method(day: DayRecord): String? = day.wakeMethod ?: if (day.goalReachedAt != null) WakeMethod.STEPS else null

    /** 眠った時刻からアラームの開始（記録がなければ予定の起床）まで。途中で目が覚めた時間は引かない。 */
    private fun sleepMin(day: DayRecord, night: NightRecord?, zone: ZoneId): Long? {
        val asleep = night?.asleepAt ?: return null
        val end = day.alarmStartedAt
            ?: day.scheduledWake?.let { day.date.atTime(it).atZone(zone).toInstant() } ?: return null
        return Duration.between(asleep, end).toMinutes().takeIf { it >= 0 }
    }

    fun row(
        day: DayRecord, night: NightRecord?, activeMin: Int?, gymMin: Long?, weekMode: String?, zone: ZoneId
    ): JSONObject = JSONObject().apply {
        put("date", day.date.toString())
        put("stop_plan", clock(night?.stopPlan, zone))
        put("stop_pressed", clock(night?.stopPressed, zone))
        put("extensions", night?.extensions ?: JSONObject.NULL)
        put("phone_last_use", clock(day.phoneLastUse, zone))
        put("asleep_at", clock(night?.asleepAt, zone))
        put("asleep_source", night?.takeIf { it.asleepAt != null }?.asleepSource ?: JSONObject.NULL)
        put("sleep_min", sleepMin(day, night, zone) ?: JSONObject.NULL)
        put("scheduled_wake", day.scheduledWake?.format(CLOCK) ?: JSONObject.NULL)
        put("goal_reached_at", clock(day.goalReachedAt, zone))
        put("wake_method", method(day) ?: JSONObject.NULL)
        put("second_sleep_alarms", day.secondSleepAlarms ?: JSONObject.NULL)
        put("slept_again", day.sleptAgain ?: JSONObject.NULL)
        put("sleepiness", day.sleepiness ?: JSONObject.NULL)
        put("outdoor_minutes", day.outdoorMinutes ?: JSONObject.NULL)
        put("success", day.success ?: JSONObject.NULL)
        put("recovery_walk", day.recoveryWalk ?: JSONObject.NULL)
        put("streak", day.streak ?: JSONObject.NULL)
        put("active_min", activeMin ?: JSONObject.NULL)
        put("gym_min", gymMin ?: JSONObject.NULL)
        put("week_mode", weekMode ?: JSONObject.NULL)
    }
}
