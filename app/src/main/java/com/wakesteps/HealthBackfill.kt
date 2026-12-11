package com.wakesteps

import android.content.Context
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.CancellationException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal class HealthBackfill(context: Context) {
    private val context = context.applicationContext
    private val store = WakeStore(this.context)

    suspend fun run() {
        val client = healthClient(context, requireBackground = false) ?: return
        try {
            val granted = client.permissionController.getGrantedPermissions()
            if (readSleep !in granted && readSteps !in granted) return
            val signature = granted.intersect(setOf(readSleep, readSteps, readHistory)).sorted().joinToString()
            val previous = store.preferences.getString("health_permissions", null)
            val now = Instant.now()
            val zone = ZoneId.systemDefault()
            val today = now.atZone(zone).toLocalDate()
            val firstRead = signature != previous
            val sleep = if (readSleep in granted) {
                val timeRange = if (firstRead) TimeRangeFilter.before(now)
                else TimeRangeFilter.between(today.minusDays(2).atStartOfDay(zone).toInstant(), now)
                try {
                    client.morningSleep(timeRange, zone)
                } catch (error: SecurityException) {
                    if (!firstRead || readHistory in granted) throw error
                    client.morningSleep(TimeRangeFilter.between(now.minus(Duration.ofDays(30)), now), zone)
                }
            } else emptyMap()
            val records = store.locked { store.records }
            val dates = (records.keys + sleep.keys).sortedDescending()
            val updates = dates.mapNotNull { date ->
                val original = records[date]
                val session = sleep[date]
                if (original == null && session == null) return@mapNotNull null
                val record = original ?: DayRecord(date, source = "healthconnect")
                val sameSleep = session == null ||
                    (record.sleepStart == session.startTime && record.sleepEnd == session.endTime)
                val updated = if (session == null) record else record.copy(
                    sleepStart = session.startTime, sleepEnd = session.endTime
                )
                val from = if (record.source == "app") record.alarmStartedAt else updated.sleepEnd
                val end = from?.plus(Duration.ofHours(1))
                val shouldRead = end != null && end <= now && readSteps in granted &&
                    (record.steps60min == null || !sameSleep || date >= today.minusDays(1))
                val steps = if (shouldRead) client.stepsBetween(checkNotNull(from), checkNotNull(end)) else null
                val measured = updated.copy(steps60min = steps ?: record.steps60min.takeIf {
                    record.source == "app" || sameSleep
                })
                measured.takeIf { it != original }
            }
            store.locked {
                val merged = store.records.toMutableMap()
                for (update in updates) {
                    val current = merged[update.date]
                    merged[update.date] = if (current == null) update else {
                        val sameWindow = (current.source == "app" && update.source == "app" &&
                            current.alarmStartedAt == update.alarmStartedAt) ||
                            (current.source == "healthconnect" && update.source == "healthconnect")
                        current.copy(
                            sleepStart = update.sleepStart ?: current.sleepStart,
                            sleepEnd = update.sleepEnd ?: current.sleepEnd,
                            steps60min = if (sameWindow) update.steps60min else current.steps60min
                        )
                    }
                }
                if (updates.isNotEmpty()) store.saveRecords(merged.values)
                store.preferences.edit().putString("health_permissions", signature).apply()
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            Log.w("WakeSteps", "Health Connect の記録を取得できませんでした。", error)
        }
    }

    private suspend fun HealthConnectClient.morningSleep(range: TimeRangeFilter, zone: ZoneId):
        Map<LocalDate, SleepSessionRecord> {
        val main = mutableMapOf<LocalDate, SleepSessionRecord>()
        var token: String? = null
        do {
            val page = readRecords(ReadRecordsRequest(SleepSessionRecord::class, range, pageToken = token))
            for (session in page.records) {
                val end = session.endZoneOffset?.let { session.endTime.atOffset(it).toLocalDateTime() }
                    ?: session.endTime.atZone(zone).toLocalDateTime()
                if (end.hour >= 12) continue
                val date = end.toLocalDate()
                val candidate = main[date]
                val duration = Duration.between(session.startTime, session.endTime)
                if (candidate == null || duration > Duration.between(candidate.startTime, candidate.endTime) ||
                    (duration == Duration.between(candidate.startTime, candidate.endTime) &&
                        session.endTime > candidate.endTime)
                ) main[date] = session
            }
            token = page.pageToken?.takeIf(String::isNotEmpty)
        } while (token != null)
        return main
    }
}
