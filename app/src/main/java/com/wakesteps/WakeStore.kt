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
    /** コードを読めないときの方法（続けて歩く）に切り替えた時刻。0なら通常（コードを読んで終わる）。 */
    val fallbackAt: Long,
    val interval: Int,
    /** 鳴り始めからの歩数。代わりの方法に切り替えたあとは、続けて歩いた分数。 */
    val steps: Int,
    val ringing: Boolean,
    val reminderAt: Long,
    val reminderElapsed: Long,
    val date: LocalDate,
    val scheduledWake: LocalTime,
    /** この日の鳴った回数。再通知で増える。 */
    val rings: Int = 1,
    /** 最後の活動（20歩以上歩いた・顔を検出した）の時刻。鳴り直すと0に戻る。 */
    val activeAt: Long = 0,
    /** 音量の段階。反応がないまま鳴るたびに上がり、活動のあとは1に戻る。 */
    val level: Int = 1,
    /** 数え終えた外歩きの分数。 */
    val walked: Int = 0
) {
    /** 支度中：活動があって音が止まっている。最後の活動から [interval] 分たつと、また鳴る。 */
    val preparing: Boolean get() = !ringing && activeAt > 0
    fun scheduledAt(zone: ZoneId): Instant = date.atTime(scheduledWake).atZone(zone).toInstant()
    val fallback: Boolean get() = fallbackAt > 0
    val goal: Int get() = WakeMethod.FALLBACK_MIN
    /** 支度の時間を過ぎたか。 */
    fun overdue(now: Long): Boolean = Pace.overdue(startedAt, now)
}

/** 起床が済んでから外歩きを判定している間の状態。正午で打ち切る。 */
data class OutdoorPhase(
    val date: LocalDate,
    val since: Instant,
    val scheduled: Instant,
    val target: Int,
    /** 直近の起床セッションが終わった時刻。二度寝で鳴らし直すと since は最初の起床に戻るので、厳しく見る30分と監視の起点にはこちらを使う。外歩きの歩数は [countFrom] から数える。 */
    val lastWake: Instant,
    val nudged: Boolean,
    val missNotified: Boolean,
    /** 最後に数えた外歩きの分数（同じ日なら二度寝で鳴らし直しても残す）。 */
    val minutes: Int,
    /** 外歩きの歩数を数え始める時刻（最初のアラームの開始）。起床の記録より前の歩行も数える。 */
    val countFrom: Instant = since
)

/** 二度寝の優しい確認の保留状態。[fireAt] に無反応なら二度寝と確定する。 */
data class GentleConfirm(val startedAt: Long, val fireAt: Long, val text: Int)

class WakeStore(context: Context) {
    val preferences = context.createDeviceProtectedStorageContext()
        .getSharedPreferences("wake_steps", Context.MODE_PRIVATE)

    val settings: AlarmSettings
        get() {
            val time = LocalTime.ofSecondOfDay(preferences.getLong("time", 7 * 3600L))
                .coerceIn(MANUAL_EARLIEST, MANUAL_LATEST)
            val weekend = LocalTime.ofSecondOfDay(preferences.getLong("weekend_time", 7 * 3600L + 30 * 60))
            val sleepWindow = preferences.getInt("sleep_window", 480)
            return AlarmSettings(
                enabled = preferences.getBoolean("enabled", false),
                time = time,
                interval = preferences.getInt("interval", 5).coerceIn(2, 10),
                soundUri = preferences.getString("sound_uri", null),
                weekendTime = weekend.coerceIn(time.minusHours(1), minOf(time.plusHours(1), MANUAL_LATEST)),
                sleepWindow = sleepWindow,
                outdoorMin = preferences.getInt("outdoor_min", 10).coerceIn(5, 30),
                phoneLead = PhoneTarget.clamp(preferences.getInt("phone_lead", PhoneTarget.START), sleepWindow),
                autoAdvance = preferences.getBoolean("auto_advance", true),
                skips = preferences.getStringSet("skip_dates", null).orEmpty().map(LocalDate::parse).toSet()
            )
        }

    val session: WakeSession?
        get() {
            val id = preferences.getLong("session", 0)
            if (id == 0L) return null
            val scheduled = Instant.ofEpochMilli(id).atZone(ZoneId.systemDefault())
            val date = preferences.getString("session_date", null)?.let(LocalDate::parse) ?: scheduled.toLocalDate()
            return WakeSession(
                id = id,
                startedAt = preferences.getLong("started_at", id),
                fallbackAt = preferences.getLong("session_fallback_at", 0),
                interval = preferences.getInt("session_interval", 5),
                steps = preferences.getInt("steps", 0),
                ringing = preferences.getBoolean("ringing", false),
                reminderAt = preferences.getLong("reminder_at", 0),
                reminderElapsed = preferences.getLong("reminder_elapsed", 0),
                date = date,
                scheduledWake = preferences.getString("session_wake", null)?.let(LocalTime::parse)
                    ?: scheduled.toLocalTime().withSecond(0).withNano(0),
                rings = records[date]?.ringCount ?: 1,
                activeAt = preferences.getLong("session_active_at", 0),
                level = preferences.getInt("ring_level", 1),
                walked = outdoorMinutes(date)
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
                lastWake = Instant.ofEpochMilli(preferences.getLong("outdoor_guard_since", preferences.getLong("outdoor_since", 0))),
                // 通知済みの印は日付ごとに持つ。二度寝で外歩きの判定をやり直しても、同じ日に同じ通知を重ねない。
                nudged = preferences.getString("nudged_date", null) == date.toString(),
                missNotified = preferences.getString("miss_notified_date", null) == date.toString(),
                minutes = outdoorMinutes(date),
                countFrom = Instant.ofEpochMilli(preferences.getLong("outdoor_count_from", preferences.getLong("outdoor_since", 0)))
            )
        }

    private fun outdoorMinutes(date: LocalDate): Int =
        if (preferences.getString("outdoor_minutes_date", null) == date.toString()) preferences.getInt("outdoor_minutes", 0) else 0

    val confirm: GentleConfirm?
        get() {
            val started = preferences.getLong("confirm_started", 0)
            if (started == 0L) return null
            return GentleConfirm(started, preferences.getLong("confirm_fire", 0), preferences.getInt("confirm_text", 0))
        }

    /** 「起きてる」と応えてから、この時刻までは確認し直さない。 */
    val awakeUntil: Instant? get() = preferences.getLong("awake_until", 0).takeIf { it > 0 }?.let(Instant::ofEpochMilli)

    /** 最近使った優しい確認の文面の番号（古い順）。 */
    fun recent(kind: String): List<Int> =
        preferences.getString("recent_$kind", "")!!.split(",").mapNotNull { it.toIntOrNull() }

    fun used(kind: String, index: Int) {
        preferences.edit().putString("recent_$kind", (recent(kind) + index).takeLast(3).joinToString(",")).apply()
    }

    /** 最近鳴らした同期済みの曲の sha256（古い順）。静か・通常は別々に覚える。 */
    fun recentTracks(kind: String): List<String> =
        preferences.getString("recent_track_$kind", "")!!.split(",").filter { it.isNotEmpty() }

    fun usedTrack(kind: String, sha256: String) {
        preferences.edit().putString("recent_track_$kind", (recentTracks(kind) + sha256).takeLast(3).joinToString(",")).apply()
    }

    /** PC の固定IDごとのペアリング用トークン（端末保護の prefs。バックアップ対象外）。 */
    fun musicToken(pcId: String): String? = preferences.getString("music_token_$pcId", null)

    fun saveMusicToken(pcId: String, token: String) {
        preferences.edit().putString("music_token_$pcId", token).apply()
    }

    fun forgetMusicToken(pcId: String) {
        preferences.edit().remove("music_token_$pcId").apply()
    }

    /** 最後に同期した PC。 */
    internal var lastMusicPc: MusicPc?
        get() = preferences.getString("music_last_pc", null)?.let {
            runCatching { JSONObject(it).let { j -> MusicPc(j.getString("id"), j.getString("name"), j.getString("host"), j.getInt("port")) } }
                .getOrNull()?.takeIf { pc -> MusicProtocol.isPrivateHost(pc.host) }
        }
        set(pc) {
            preferences.edit().putString(
                "music_last_pc",
                pc?.let { JSONObject().put("id", it.id).put("name", it.name).put("host", it.host).put("port", it.port).toString() }
            ).apply()
        }

    internal fun startConfirm(now: Long, fireAt: Long, text: Int) = locked {
        preferences.edit().putLong("confirm_started", now).putLong("confirm_fire", fireAt).putInt("confirm_text", text).persist()
    }

    internal fun clearConfirm() = locked {
        preferences.edit().clearConfirm().persist()
    }

    /** 「起きてる」への応答。確認を取り消し、10分は確認し直さない。 */
    internal fun answerAwake(now: Long) = locked {
        preferences.edit().clearConfirm().putLong("awake_until", now + SleepWatch.COOLDOWN_MIN * 60_000L).persist()
    }

    /** 朝のTODOのチェック。日付ごとに持つ。外歩きの達成か正午で消え、二度寝で鳴らし直しても同じ日なら残る。 */
    val checklist: Set<MorningStep>
        get() = MorningRoutine.withEntrance(checked, outdoorPhase?.date == LocalDate.now())

    /** 本人が済ませた手順だけ。玄関は起床が済んだかどうかで決まるので、保存しない（鳴らし直すと未達に戻る）。 */
    private val checked: Set<MorningStep>
        get() = MorningRoutine.load(
            preferences.getString("todo_date", null)?.let(LocalDate::parse),
            MorningRoutine.decode(preferences.getString("todo_done", null)), LocalDate.now()
        )

    internal fun checkStep(step: MorningStep) = locked {
        preferences.edit().putString("todo_date", LocalDate.now().toString())
            .putString("todo_done", MorningRoutine.encode(checked + step)).persist()
    }

    /** 朝のTODOを閉じた時刻。10分は自動で出さない。 */
    var morningDismissedAt: Instant?
        get() = preferences.getLong("morning_dismissed", 0).takeIf { it > 0 }?.let(Instant::ofEpochMilli)
        set(value) { preferences.edit().putLong("morning_dismissed", value?.toEpochMilli() ?: 0).apply() }

    /** 直近3分ずっと歩いていた（定期確認の結果）。この時刻まで有効。 */
    var walkingUntil: Instant?
        get() = preferences.getLong("walking_until", 0).takeIf { it > 0 }?.let(Instant::ofEpochMilli)
        set(value) { preferences.edit().putLong("walking_until", value?.toEpochMilli() ?: 0).apply() }

    internal fun saveOutdoorMinutes(date: LocalDate, minutes: Int) {
        preferences.edit().putString("outdoor_minutes_date", date.toString()).putInt("outdoor_minutes", minutes).apply()
    }

    private fun SharedPreferences.Editor.clearChecklist() = remove("todo_date").remove("todo_done").remove("walking_until")

    private fun SharedPreferences.Editor.clearConfirm() =
        remove("confirm_started").remove("confirm_fire").remove("confirm_text")

    /** 同期先の Apps Script URL。アプリで入力した値を優先し、なければビルド時の値。 */
    val sheetUrl: String
        get() = preferences.getString("sheet_url", null)?.trim()?.takeIf { it.isNotEmpty() }
            ?: BuildConfig.SHEET_URL.trim()

    fun saveSheetUrl(url: String) {
        preferences.edit().putString("sheet_url", url.trim()).apply()
    }

    /** 夜の声かけ（初期値はオン）。健康ルールの履歴には残さない。 */
    var nightEnabled: Boolean
        get() = preferences.getBoolean("night_enabled", true)
        set(value) { preferences.edit().putBoolean("night_enabled", value).apply() }

    /** 寝る準備と寝つきの時間を手動で決めたときの分。null なら自動。 */
    var prepManual: Int?
        get() = preferences.getInt("prep_manual", 0).takeIf { it > 0 }
        set(value) {
            preferences.edit().putInt("prep_manual", value?.coerceIn(PrepTime.MANUAL_MIN, PrepTime.MANUAL_MAX) ?: 0).apply()
        }

    /** 夜の記録（起床の日付ごと、60日分）。起床の記録とは別に持つ。 */
    internal val nights: Map<LocalDate, NightRecord>
        get() = readArray("nights").objects()
            .mapNotNull { runCatching { NightRecord.fromJson(it) }.getOrNull() }.associateBy { it.date }

    internal fun night(date: LocalDate): NightRecord = nights[date] ?: NightRecord(date)

    internal fun updateNight(date: LocalDate, change: (NightRecord) -> NightRecord) = locked {
        val all = nights.toMutableMap()
        val old = all[date]
        val new = change(old ?: NightRecord(date))
        if (new == old) return@locked
        all[date] = new
        preferences.edit().putString("nights", JSONArray(NightRecord.pruned(all.values).map { it.toJson() }).toString()).persist()
    }

    val nightAt get() = preferences.getLong("night_at", 0)

    fun recordNight(at: Long) {
        preferences.edit().putLong("night_at", at).apply()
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
            .putInt("interval", settings.interval).putBoolean("auto_advance", settings.autoAdvance)
            .putString("sound_uri", settings.soundUri)
            .putString("alarm_days", dates.toString())
            .putHistory(history).persist()
    }

    /** 鳴らさない日は [saveSettings] では変えず、ここだけで変える。 */
    internal fun saveSkips(dates: Set<LocalDate>) {
        preferences.edit().putStringSet("skip_dates", dates.map { it.toString() }.toSet()).persist()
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
            sleepiness = previous?.sleepiness,
            sleepStart = previous?.sleepStart,
            sleepEnd = previous?.sleepEnd,
            success = false
        )
        preferences.edit().putLong("session", id)
            .putLong("started_at", startedAt)
            .putString("session_date", date.toString())
            .putString("session_wake", log.getValue(date).scheduledWake.toString())
            .putLong("session_fallback_at", if (WakeMethod.startsInFallback(entranceHash)) startedAt else 0)
            .putInt("session_interval", settings.interval)
            .putInt("steps", 0).resetPace(level = 1)
            .putBoolean("completed", false).putBoolean("ringing", true)
            .putRecords(log.values).persist()
    }

    fun recordReminder(at: Long, elapsed: Long, ring: Boolean = false) = locked {
        val editor = preferences.edit().putLong("reminder_at", at).putLong("reminder_elapsed", elapsed)
        val active = session
        if (ring && active != null) editor.ringAgain(active).persist() else editor.apply()
    }

    /** 静かだったアラームをもう一度鳴らす。先に終わった・鳴っているときは false。 */
    internal fun ringAgain(expectedId: Long): Boolean = locked {
        val active = session?.takeIf { it.id == expectedId && !it.ringing } ?: return@locked false
        preferences.edit().ringAgain(active).persist()
        true
    }

    private fun SharedPreferences.Editor.ringAgain(active: WakeSession): SharedPreferences.Editor {
        val log = records.toMutableMap()
        val record = log[active.date] ?: active.toRecord()
        log[active.date] = record.copy(ringCount = (record.ringCount ?: 1) + 1)
        return putRecords(log.values).putInt("ring_level", Pace.nextLevel(active.level, active.activeAt > 0))
            .remove("session_active_at").putBoolean("ringing", true)
    }

    /** 活動があった：音を止め、次に鳴る時刻をここから数え直す。 */
    internal fun markActive(expectedId: Long, now: Long): Boolean = locked {
        if (session?.id != expectedId) return@locked false
        preferences.edit().putLong("session_active_at", now).putBoolean("ringing", false).persist()
        true
    }

    /** 歩数センサーの累計のうち、前の活動までに数えた分。まだ読んでいなければ null。 */
    internal var paceBase: Long?
        get() = preferences.getLong("pace_base", -1).takeIf { it >= 0 }
        set(value) { preferences.edit().putLong("pace_base", value ?: -1).apply() }

    private fun SharedPreferences.Editor.resetPace(level: Int) =
        putInt("ring_level", level).remove("session_active_at").remove("pace_base")

    fun silence() {
        preferences.edit().putBoolean("ringing", false).apply()
    }

    fun count(steps: Int) {
        preferences.edit().putInt("steps", steps).apply()
    }

    /** 玄関のコードを読めないとき：このセッションを、この時刻から3分続けて歩いて終わる形に切り替える。 */
    fun startFallback(expectedId: Long, now: Long): Boolean = locked {
        val active = session?.takeIf { it.id == expectedId && !it.fallback } ?: return@locked false
        preferences.edit().putLong("session_fallback_at", now).putInt("steps", 0).persist()
        true
    }

    /**
     * 起床セッションを終える。[reachedAt] は起床の時刻、[guardSince] は二度寝の見守りの起点。
     * 歩数が遅れて届いたときは [reachedAt] が過去になるので、見守りは終わったと分かった時刻から始める。
     */
    fun end(expectedId: Long, reachedAt: Instant, method: String, guardSince: Instant = reachedAt): Boolean = locked {
        val active = session?.takeIf { it.id == expectedId } ?: return@locked false
        val log = records.toMutableMap()
        val record = log[active.date] ?: active.toRecord()
        val started = record.alarmStartedAt ?: Instant.ofEpochMilli(active.startedAt)
        // 二度寝チェックで鳴らし直した回は、最初に起きた時刻のまま判定する（外歩きの歩数は、最初のアラームの開始から数える）。
        val firstWake = record.goalReachedAt
        val wokeAt = firstWake ?: reachedAt
        log[active.date] = record.copy(
            goalReachedAt = wokeAt,
            minutesToGoal = Duration.between(started, wokeAt).toMinutes().coerceAtLeast(0),
            wakeMethod = method,
            success = false
        )
        val scheduled = active.date.atTime(active.scheduledWake).atZone(ZoneId.systemDefault()).toInstant()
        preferences.edit().remove("session").remove("session_active_at").remove("reminder_at").remove("reminder_elapsed")
            .putBoolean("ringing", false).putBoolean("completed", true)
            .putString("outdoor_date", active.date.toString())
            .putLong("outdoor_since", wokeAt.toEpochMilli())
            .putLong("outdoor_count_from", started.toEpochMilli())
            .putLong("outdoor_scheduled", scheduled.toEpochMilli())
            .putInt("outdoor_target", settings.outdoorMin)
            .putLong("outdoor_guard_since", guardSince.toEpochMilli())
            .putRecords(log.values).persist()
        true
    }

    /**
     * 今日は休む：起床セッションを外歩きも二度寝の見守りも始めずに終え、その日を休みにする。
     * 再通知の鳴り直しの回でも、外歩きの判定と確認を片づける。
     */
    internal fun endRest(expectedId: Long): Boolean = locked {
        val active = session?.takeIf { it.id == expectedId } ?: return@locked false
        val log = records.toMutableMap()
        val record = log[active.date] ?: active.toRecord()
        log[active.date] = record.copy(wakeMethod = WakeMethod.REST, success = null)
        preferences.edit().clearOutdoor().clearConfirm().clearChecklist().remove("awake_until")
            .remove("session").remove("session_active_at").remove("reminder_at").remove("reminder_elapsed")
            .putBoolean("ringing", false).putBoolean("completed", true)
            .putRecords(log.values).persist()
        true
    }

    /** 休みにした日付。週の回数の判定に使う。 */
    internal val restDates: List<LocalDate>
        get() = records.values.filter { it.wakeMethod == WakeMethod.REST }.map { it.date }

    /** 玄関のコードの SHA-256（形式＋値）。画像や値そのものは持たない。 */
    var entranceHash: String?
        get() = preferences.getString("entrance_hash", null)
        set(value) { preferences.edit().putString("entrance_hash", value).apply() }

    /** 室内の手順の完了や歩行など、起きている印。静止を見る窓はここから数え直す。 */
    var activityAt: Instant?
        get() = preferences.getLong("activity_at", 0).takeIf { it > 0 }?.let(Instant::ofEpochMilli)
        set(value) { preferences.edit().putLong("activity_at", value?.toEpochMilli() ?: 0).apply() }

    /** アラームの画面で本人がスキャナーを開いた時刻（0なら閉じている）。音量を下げるのは、この時刻から60秒だけ。 */
    var scannerAt: Long
        get() = preferences.getLong("scanner_at", 0)
        set(value) { preferences.edit().putLong("scanner_at", value).apply() }

    /** 自動で早める機能の最初の確認日、最後に評価した日、最後の結果（日付|advance か hold|理由）。 */
    internal val advanceStart: LocalDate? get() = preferences.getString("advance_start", null)?.let(LocalDate::parse)
    internal val advanceEval: LocalDate? get() = preferences.getString("advance_eval", null)?.let(LocalDate::parse)
    internal val advanceResult: String? get() = preferences.getString("advance_result", null)

    internal fun saveAdvanceStart(date: LocalDate) {
        preferences.edit().putString("advance_start", date.toString()).apply()
    }

    internal fun saveAdvanceResult(date: LocalDate, advanced: Boolean, reason: String) {
        preferences.edit().putString("advance_eval", date.toString())
            .putString("advance_result", "$date|${if (advanced) "advance" else "hold"}|$reason").apply()
    }

    internal val phoneEval: LocalDate? get() = preferences.getString("phone_eval", null)?.let(LocalDate::parse)

    internal fun savePhoneLead(lead: Int, date: LocalDate) {
        preferences.edit().putInt("phone_lead", lead).putString("phone_eval", date.toString()).apply()
    }

    /** 自己申告を尋ねた日。同じ日に2回尋ねない。 */
    var sleptAskedDate: String?
        get() = preferences.getString("slept_asked", null)
        set(value) { preferences.edit().putString("slept_asked", value).apply() }

    /** [flag]（nudged_date / miss_notified_date）に外歩きの日付を記録する。 */
    internal fun markOutdoor(flag: String) = locked {
        val date = outdoorPhase?.date ?: return@locked
        preferences.edit().putString(flag, date.toString()).persist()
    }

    /**
     * 外歩きの判定を終える。[reachedAt] が null なら未達。成功でない到達はリカバリー散歩として記録する。
     * 休みにした日は書き換えない。記録を書いたときだけ true。
     */
    internal fun finishOutdoor(date: LocalDate, reachedAt: Instant?, minutes: Int, success: Boolean): Boolean = locked {
        val log = records.toMutableMap()
        val record = log[date]?.takeIf { it.wakeMethod != WakeMethod.REST }
        if (record != null) {
            log[date] = record.copy(
                outdoorReachedAt = reachedAt, outdoorMinutes = minutes, success = success,
                recoveryWalk = if (success) null else reachedAt != null
            )
        }
        preferences.edit().clearOutdoor().clearConfirm().clearChecklist().remove("awake_until").putRecords(log.values).persist()
        record != null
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
            secondSleepAlarms = (record.secondSleepAlarms ?: 0) + 1
        )
        val current = settings
        preferences.edit().clearOutdoor().clearConfirm().putLong("session", now)
            .putLong("started_at", now)
            .putString("session_date", phase.date.toString())
            .putString("session_wake", wake.toString())
            .putLong("session_fallback_at", if (WakeMethod.startsInFallback(entranceHash)) now else 0)
            .putInt("session_interval", current.interval)
            .putInt("steps", 0).resetPace(level = 2)
            .putBoolean("completed", false).putBoolean("ringing", true)
            .putRecords(log.values).persist()
        session
    }

    /** 確認が保留中のときだけ二度寝として鳴らし直す。応答と競合したら null。 */
    internal fun rewakeIfPending(now: Long): WakeSession? = locked {
        if (confirm == null) null else rewake(now)
    }

    private fun SharedPreferences.Editor.clearOutdoor() = remove("outdoor_date").remove("outdoor_since")
        .remove("outdoor_scheduled").remove("outdoor_target").remove("outdoor_guard_since")
        .remove("outdoor_count_from")

    internal fun clearSession() {
        preferences.edit().clearOutdoor().clearConfirm().clearChecklist().remove("awake_until")
            .remove("session").remove("session_active_at").remove("reminder_at").remove("reminder_elapsed")
            .putBoolean("ringing", false).putBoolean("completed", false).persist()
    }

    private fun WakeSession.toRecord() = DayRecord(
        date = date, scheduledWake = scheduledWake, alarmStartedAt = Instant.ofEpochMilli(startedAt),
        ringCount = 1, success = false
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
