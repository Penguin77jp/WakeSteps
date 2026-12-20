package com.wakesteps

import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * シートの log タブの1行。管理できる量に絞った17列だけを送る。
 * 端末の保存形式（[DayRecord.toJson]）とは別に作る。時刻は端末の現地時刻の HH:mm。
 */
internal object SheetLog {
    val COLUMNS = listOf(
        "date", "phone_last_use", "scheduled_wake", "goal_reached_at", "ring_count", "wake_method",
        "second_sleep_alarms", "slept_again", "outdoor_minutes", "success", "recovery_walk", "streak",
        "sleepiness", "active_min", "gym_min", "gym_start", "week_mode"
    )

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

    private fun clock(time: Instant?, zone: ZoneId): Any = time?.atZone(zone)?.format(CLOCK) ?: JSONObject.NULL

    /** 過去の記録は起床の方法を持たない。起床の時刻があれば、歩数で終えたものとして出す。 */
    fun method(day: DayRecord): String? = day.wakeMethod ?: if (day.goalReachedAt != null) WakeMethod.STEPS else null

    fun row(
        day: DayRecord, activeMin: Int?, gymMin: Long?, gymStart: Instant?, weekMode: String?, zone: ZoneId
    ): JSONObject = JSONObject().apply {
        put("date", day.date.toString())
        put("phone_last_use", clock(day.phoneLastUse, zone))
        put("scheduled_wake", day.scheduledWake?.format(CLOCK) ?: JSONObject.NULL)
        put("goal_reached_at", clock(day.goalReachedAt, zone))
        put("ring_count", day.ringCount ?: JSONObject.NULL)
        put("wake_method", method(day) ?: JSONObject.NULL)
        put("second_sleep_alarms", day.secondSleepAlarms ?: JSONObject.NULL)
        put("slept_again", day.sleptAgain ?: JSONObject.NULL)
        put("outdoor_minutes", day.outdoorMinutes ?: JSONObject.NULL)
        put("success", day.success ?: JSONObject.NULL)
        put("recovery_walk", day.recoveryWalk ?: JSONObject.NULL)
        put("streak", day.streak ?: JSONObject.NULL)
        put("sleepiness", day.sleepiness ?: JSONObject.NULL)
        put("active_min", activeMin ?: JSONObject.NULL)
        put("gym_min", gymMin ?: JSONObject.NULL)
        put("gym_start", clock(gymStart, zone))
        put("week_mode", weekMode ?: JSONObject.NULL)
    }
}
