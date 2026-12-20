package com.wakesteps

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

internal fun JSONObject.field(key: String): String? =
    if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

internal fun proposalFromJson(row: JSONObject) = Proposal(
    id = row.getString("id"),
    createdAt = Instant.parse(row.getString("created_at")),
    proposer = row.getString("proposer"),
    key = row.optString("key"),
    value = row.optString("value"),
    reason = row.optString("reason"),
    status = ProposalStatus.valueOf(row.getString("status")),
    decidedAt = row.field("decided_at")?.let(Instant::parse),
    resultReason = row.field("result_reason"),
    oldValue = row.field("old_value")
)

internal fun Proposal.toJson(full: Boolean = true) = JSONObject().apply {
    put("id", id)
    put("status", status.name)
    put("decided_at", decidedAt?.toString() ?: JSONObject.NULL)
    put("result_reason", resultReason ?: JSONObject.NULL)
    if (full) {
        put("created_at", createdAt.toString())
        put("proposer", proposer)
        put("key", key)
        put("value", value)
        put("reason", reason)
        put("old_value", oldValue ?: JSONObject.NULL)
    }
}

internal fun dayFromJson(row: JSONObject) = DayRecord(
    date = LocalDate.parse(row.getString("date")),
    source = row.getString("source"),
    scheduledWake = row.field("scheduled_wake")?.let(LocalTime::parse),
    alarmStartedAt = row.field("alarm_started_at")?.let(Instant::parse),
    goalReachedAt = row.field("goal_reached_at")?.let(Instant::parse),
    minutesToGoal = row.field("minutes_to_goal")?.toLong(),
    ringCount = row.field("ring_count")?.toInt(),
    stepGoal = row.field("step_goal")?.toInt(),
    steps60min = row.field("steps_60min")?.toLong(),
    sleepiness = row.field("sleepiness")?.toInt(),
    sleepStart = row.field("sleep_start")?.let(Instant::parse),
    sleepEnd = row.field("sleep_end")?.let(Instant::parse),
    success = row.field("success")?.toBooleanStrictOrNull(),
    freezeUsed = row.field("freeze_used")?.toBooleanStrictOrNull(),
    streak = row.field("streak")?.toInt(),
    outdoorReachedAt = row.field("outdoor_reached_at")?.let(Instant::parse),
    outdoorMinutes = row.field("outdoor_minutes")?.toInt(),
    secondSleepAlarms = row.field("second_sleep_alarms")?.toInt(),
    recoveryWalk = row.field("recovery_walk")?.toBooleanStrictOrNull(),
    phoneLastUse = row.field("phone_last_use")?.let(Instant::parse),
    wakeMethod = row.field("wake_method"),
    sleptAgain = row.field("slept_again")?.toBooleanStrictOrNull()
)

internal fun DayRecord.toJson() = JSONObject().apply {
    put("date", date.toString())
    put("source", source)
    put("day_type", if (date.isWeekend) "weekend" else "weekday")
    put("scheduled_wake", scheduledWake?.toString() ?: JSONObject.NULL)
    put("alarm_started_at", alarmStartedAt?.toString() ?: JSONObject.NULL)
    put("goal_reached_at", goalReachedAt?.toString() ?: JSONObject.NULL)
    put("minutes_to_goal", minutesToGoal ?: JSONObject.NULL)
    put("ring_count", ringCount ?: JSONObject.NULL)
    put("step_goal", stepGoal ?: JSONObject.NULL)
    put("steps_60min", steps60min ?: JSONObject.NULL)
    put("sleepiness", sleepiness ?: JSONObject.NULL)
    put("sleep_start", sleepStart?.toString() ?: JSONObject.NULL)
    put("sleep_end", sleepEnd?.toString() ?: JSONObject.NULL)
    put("success", success ?: JSONObject.NULL)
    put("freeze_used", freezeUsed ?: JSONObject.NULL)
    put("streak", streak ?: JSONObject.NULL)
    put("outdoor_reached_at", outdoorReachedAt?.toString() ?: JSONObject.NULL)
    put("outdoor_minutes", outdoorMinutes ?: JSONObject.NULL)
    put("second_sleep_alarms", secondSleepAlarms ?: JSONObject.NULL)
    put("recovery_walk", recoveryWalk ?: JSONObject.NULL)
    put("phone_last_use", phoneLastUse?.toString() ?: JSONObject.NULL)
    put("wake_method", wakeMethod ?: JSONObject.NULL)
    put("slept_again", sleptAgain ?: JSONObject.NULL)
}
