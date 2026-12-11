package com.wakesteps

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

data class WakeSession(
    val id: Long,
    val startedAt: Long,
    val goal: Int,
    val interval: Int,
    val steps: Int,
    val ringing: Boolean,
    val reminderAt: Long,
    val reminderElapsed: Long,
    val date: LocalDate,
    val scheduledWake: LocalTime
)

/** 起床の歩数に達してから外歩きを判定している間の状態。正午で打ち切る。 */
data class OutdoorPhase(
    val date: LocalDate,
    val since: Instant,
    val scheduled: Instant,
    val target: Int,
    val sleepChecked: Boolean,
    val nudged: Boolean,
    val missNotified: Boolean
)

class WakeStore(context: Context) {
    val preferences = context.createDeviceProtectedStorageContext()
        .getSharedPreferences("wake_steps", Context.MODE_PRIVATE)

    val settings: AlarmSettings
        get() {
            val time = LocalTime.ofSecondOfDay(preferences.getLong("time", 7 * 3600L))
                .coerceIn(MANUAL_EARLIEST, MANUAL_LATEST)
            val weekend = LocalTime.ofSecondOfDay(preferences.getLong("weekend_time", 7 * 3600L + 30 * 60))
            return AlarmSettings(
                enabled = preferences.getBoolean("enabled", false),
                time = time,
                interval = preferences.getInt("interval", 5).coerceIn(2, 10),
                goal = preferences.getInt("goal", 30).coerceIn(20, 100),
                soundUri = preferences.getString("sound_uri", null),
                weekendTime = weekend.coerceIn(time.minusHours(1), time.plusHours(1)),
                sleepWindow = preferences.getInt("sleep_window", 480),
                outdoorMin = preferences.getInt("outdoor_min", 10).coerceIn(5, 30)
            )
        }

    val session: WakeSession?
        get() {
            val id = preferences.getLong("session", 0)
            if (id == 0L) return null
            val scheduled = Instant.ofEpochMilli(id).atZone(ZoneId.systemDefault())
            return WakeSession(
                id = id,
                startedAt = preferences.getLong("started_at", id),
                goal = preferences.getInt("session_goal", 30),
                interval = preferences.getInt("session_interval", 5),
                steps = preferences.getInt("steps", 0),
                ringing = preferences.getBoolean("ringing", false),
                reminderAt = preferences.getLong("reminder_at", 0),
                reminderElapsed = preferences.getLong("reminder_elapsed", 0),
                date = preferences.getString("session_date", null)?.let(LocalDate::parse) ?: scheduled.toLocalDate(),
                scheduledWake = preferences.getString("session_wake", null)?.let(LocalTime::parse)
                    ?: scheduled.toLocalTime().withSecond(0).withNano(0)
            )
        }

    val outdoorPhase: OutdoorPhase?
        get() {
            val date = preferences.getString("outdoor_date", null)?.let(LocalDate::parse) ?: return null
            return OutdoorPhase(
                date = date,
                since = Instant.ofEpochMilli(preferences.getLong("outdoor_since", 0)),
                scheduled = Instant.ofEpochMilli(preferences.getLong("outdoor_scheduled", 0)),
                target = preferences.getInt("outdoor_target", 10),
                sleepChecked = preferences.getBoolean("outdoor_sleep_checked", false),
                nudged = preferences.getBoolean("outdoor_nudged", false),
                missNotified = preferences.getBoolean("outdoor_miss_notified", false)
            )
        }

    /** 同期先の Apps Script URL。アプリで入力した値を優先し、なければビルド時の値。 */
    val sheetUrl: String
        get() = preferences.getString("sheet_url", null)?.trim()?.takeIf { it.isNotEmpty() }
            ?: BuildConfig.SHEET_URL.trim()

    fun saveSheetUrl(url: String) {
        preferences.edit().putString("sheet_url", url.trim()).apply()
    }

    val dailyAt get() = preferences.getLong("daily_at", 0)
    val bedtimeAt get() = preferences.getLong("bedtime_at", 0)
    val completed get() = preferences.getBoolean("completed", false)

    internal val proposals get() = readArray("proposals").objects().map(::proposalFromJson)
    internal val records get() = readArray("records").objects().map(::dayFromJson).associateBy { it.date }
    internal val firstDate get() = preferences.getString("tracking_start", null)?.let(LocalDate::parse)
    internal val enableHistory: Map<LocalDate, Boolean>
        get() {
            val history = JSONObject(preferences.getString("alarm_days", "{}")!!)
            return history.keys().asSequence().associate { LocalDate.parse(it) to history.getBoolean(it) }
        }

    internal fun <T> locked(action: () -> T): T = synchronized(lock, action)

    internal fun initialize(today: LocalDate) = locked {
        if (firstDate == null) {
            preferences.edit().putString("tracking_start", today.toString())
                .putString("alarm_days", JSONObject().put(today.toString(), settings.enabled).toString()).persist()
        }
    }

    internal fun saveSettings(settings: AlarmSettings, history: List<Proposal>, today: LocalDate) {
        val dates = JSONObject(preferences.getString("alarm_days", "{}")!!)
        if (settings.enabled != this.settings.enabled) dates.put(today.toString(), settings.enabled)
        preferences.edit().putBoolean("enabled", settings.enabled)
            .putLong("time", settings.time.toSecondOfDay().toLong())
            .putLong("weekend_time", settings.weekendTime.toSecondOfDay().toLong())
            .putInt("sleep_window", settings.sleepWindow)
            .putInt("outdoor_min", settings.outdoorMin)
            .putInt("interval", settings.interval).putInt("goal", settings.goal)
            .putString("sound_uri", settings.soundUri)
            .putString("alarm_days", dates.toString())
            .putHistory(history).persist()
    }

    internal fun saveProposals(history: List<Proposal>) {
        preferences.edit().putHistory(history).persist()
    }

    internal fun saveRecords(records: Collection<DayRecord>) {
        preferences.edit().putRecords(records).persist()
    }

    fun recordDaily(at: Long) {
        preferences.edit().putLong("daily_at", at).apply()
    }

    fun recordBedtime(at: Long) {
        preferences.edit().putLong("bedtime_at", at).apply()
    }

    fun begin(settings: AlarmSettings, id: Long, startedAt: Long) = locked {
        val scheduled = Instant.ofEpochMilli(id).atZone(ZoneId.systemDefault())
        val date = scheduled.toLocalDate()
        initialize(date)
        val log = records.toMutableMap()
        val previous = log[date]
        log[date] = DayRecord(
            date = date,
            scheduledWake = scheduled.toLocalTime().withSecond(0).withNano(0),
            alarmStartedAt = Instant.ofEpochMilli(startedAt),
            ringCount = 1,
            stepGoal = settings.goal,
            sleepiness = previous?.sleepiness,
            sleepStart = previous?.sleepStart,
            sleepEnd = previous?.sleepEnd,
            success = false
        )
        preferences.edit().putLong("session", id)
            .putLong("started_at", startedAt)
            .putString("session_date", date.toString())
            .putString("session_wake", log.getValue(date).scheduledWake.toString())
            .putInt("session_goal", settings.goal).putInt("session_interval", settings.interval)
            .putInt("steps", 0)
            .putBoolean("completed", false).putBoolean("ringing", true)
            .putRecords(log.values).persist()
    }

    fun recordReminder(at: Long, elapsed: Long, ring: Boolean = false) = locked {
        val editor = preferences.edit().putLong("reminder_at", at).putLong("reminder_elapsed", elapsed)
        if (ring) {
            session?.let { active ->
                val log = records.toMutableMap()
                val record = log[active.date] ?: active.toRecord()
                log[active.date] = record.copy(ringCount = (record.ringCount ?: 1) + 1)
                editor.putRecords(log.values)
            }
            editor.putBoolean("ringing", true).persist()
        } else editor.apply()
    }

    fun silence() {
        preferences.edit().putBoolean("ringing", false).apply()
    }

    fun count(steps: Int) {
        preferences.edit().putInt("steps", steps).apply()
    }

    fun end(expectedId: Long, reachedAt: Instant): Boolean = locked {
        val active = session?.takeIf { it.id == expectedId } ?: return@locked false
        val log = records.toMutableMap()
        val record = log[active.date] ?: active.toRecord()
        val started = record.alarmStartedAt ?: Instant.ofEpochMilli(active.startedAt)
        // 二度寝チェックで鳴らし直した回は、最初に起きた時刻のまま判定する（外歩きの60分もそこから数える）。
        val firstWake = record.goalReachedAt
        val wokeAt = firstWake ?: reachedAt
        log[active.date] = record.copy(
            goalReachedAt = wokeAt,
            minutesToGoal = Duration.between(started, wokeAt).toMinutes().coerceAtLeast(0),
            success = false
        )
        val scheduled = active.date.atTime(active.scheduledWake).atZone(ZoneId.systemDefault()).toInstant()
        preferences.edit().remove("session").remove("reminder_at").remove("reminder_elapsed")
            .putBoolean("ringing", false).putBoolean("completed", true)
            .putString("outdoor_date", active.date.toString())
            .putLong("outdoor_since", wokeAt.toEpochMilli())
            .putLong("outdoor_scheduled", scheduled.toEpochMilli())
            .putInt("outdoor_target", settings.outdoorMin)
            .putBoolean("outdoor_sleep_checked", firstWake != null)
            .putBoolean("outdoor_nudged", false)
            .putBoolean("outdoor_miss_notified", false)
            .putRecords(log.values).persist()
        true
    }

    internal fun markOutdoor(flag: String) {
        preferences.edit().putBoolean(flag, true).persist()
    }

    /** 外歩きの判定を終える。[reachedAt] が null なら未達。成功でない到達はリカバリー散歩として記録する。 */
    internal fun finishOutdoor(date: LocalDate, reachedAt: Instant?, minutes: Int, success: Boolean) = locked {
        val log = records.toMutableMap()
        log[date]?.let { record ->
            log[date] = record.copy(
                outdoorReachedAt = reachedAt, outdoorMinutes = minutes, success = success,
                recoveryWalk = if (success) null else reachedAt != null
            )
        }
        preferences.edit().clearOutdoor().putRecords(log.values).persist()
    }

    /** 外歩きの判定がなかった日（アラームが鳴らなかった、正午まで起きなかった等）のリカバリー散歩を記録する。 */
    internal fun recordRecovery(date: LocalDate, scheduledWake: LocalTime, minutes: Int, recovered: Boolean) = locked {
        val log = records.toMutableMap()
        val record = log[date] ?: DayRecord(date, scheduledWake = scheduledWake, success = false)
        if (record.success == true || record.recoveryWalk != null) return@locked
        log[date] = record.copy(outdoorMinutes = minutes, recoveryWalk = recovered)
        preferences.edit().putRecords(log.values).persist()
    }

    /** 二度寝チェック：外歩きの判定をやめ、同じ日の起床セッションをもう一度始める。 */
    internal fun rewake(now: Long): WakeSession? = locked {
        val phase = outdoorPhase ?: return@locked null
        val log = records.toMutableMap()
        val record = log[phase.date] ?: return@locked null
        val wake = record.scheduledWake ?: return@locked null
        log[phase.date] = record.copy(
            ringCount = (record.ringCount ?: 1) + 1,
            secondSleepAlarms = (record.secondSleepAlarms ?: 0) + 1,

        )
        val current = settings
        preferences.edit().clearOutdoor().putLong("session", now)
            .putLong("started_at", now)
            .putString("session_date", phase.date.toString())
            .putString("session_wake", wake.toString())
            .putInt("session_goal", current.goal).putInt("session_interval", current.interval)
            .putInt("steps", 0)
            .putBoolean("completed", false).putBoolean("ringing", true)
            .putRecords(log.values).persist()
        session
    }

    private fun SharedPreferences.Editor.clearOutdoor() = remove("outdoor_date").remove("outdoor_since")
        .remove("outdoor_scheduled").remove("outdoor_target").remove("outdoor_sleep_checked")
        .remove("outdoor_nudged").remove("outdoor_miss_notified")

    internal fun clearSession() {
        preferences.edit().clearOutdoor().remove("session").remove("reminder_at").remove("reminder_elapsed")
            .putBoolean("ringing", false).putBoolean("completed", false).persist()
    }

    private fun WakeSession.toRecord() = DayRecord(
        date = date, scheduledWake = scheduledWake, alarmStartedAt = Instant.ofEpochMilli(startedAt),
        ringCount = 1, stepGoal = goal, success = false
    )

    private fun readArray(key: String) = JSONArray(preferences.getString(key, "[]"))

    private fun SharedPreferences.Editor.putHistory(history: List<Proposal>) =
        putString("proposals", JSONArray(history.map { it.toJson() }).toString())

    private fun SharedPreferences.Editor.putRecords(records: Collection<DayRecord>) =
        putString("records", JSONArray(records.map { it.toJson() }).toString())

    private fun SharedPreferences.Editor.persist() {
        check(commit()) { "WakeSteps の記録を保存できませんでした。" }
    }

    private companion object {
        val lock = Any()
    }
}
