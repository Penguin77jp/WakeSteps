package com.wakesteps

import android.content.Context
import org.json.JSONObject
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.UUID

data class WaitingProposal(val id: String, val key: String, val oldValue: String, val newValue: String, val reason: String)

sealed interface ChangeResult {
    data object Applied : ChangeResult
    data class Rejected(val reason: String) : ChangeResult
}

/**
 * UI 用の窓口。端末保護ストレージのデータを返す。
 * 更新と全件読み取りはディスク I/O を伴うため、必要に応じてバックグラウンドで呼ぶ。
 */
class WakeRepository(context: Context, private val clock: Clock = Clock.systemUTC()) {
    private val context = context.applicationContext
    private val store = WakeStore(this.context)
    private val rules = RuleEngine()

    init {
        store.initialize(now().toLocalDate())
    }

    /** 現在の設定。進行中の起床セッションは開始時点の歩数目標と再通知間隔を使う。 */
    val settings: AlarmSettings get() = store.settings

    /** 現在の設定で次に鳴る予定の起床アラーム。無効時は null。 */
    val nextWake: ZonedDateTime? get() = settings.let { if (it.enabled) it.nextWake(now()) else null }

    /** 次の就寝リマインダー。翌朝の曜日に対応し、起床アラームが無効なら null。 */
    val nextBedtimeReminder: ZonedDateTime?
        get() = settings.let { if (it.enabled) it.nextBedtimeReminder(now()) else null }

    /** 進行中の起床セッション（目標歩数、現在歩数、鳴動状態を含む）。 */
    val activeSession: WakeSession? get() = store.session

    /** 外歩きを判定中なら、その状態（起床時刻、目標分数）。 */
    val outdoorPhase: OutdoorPhase? get() = store.outdoorPhase

    /** 直近の起床アラームの記録。未達の場合は到達時刻が null。 */
    val latestWakeResult: DayRecord?
        get() = dailyRecords().firstOrNull { it.alarmStartedAt != null }

    /** 現在の連続成功日数。 */
    val streak: Int get() = streakSnapshot().streak

    /** 当月にあと何回、失敗日を保護できるか。 */
    val remainingProtections: Int get() = streakSnapshot().remainingProtections

    /** 今日を含む直近7日の日付と状態。成功していない今日は正午まで FUTURE。 */
    fun lastSevenDays(): Map<LocalDate, DayStatus> {
        val today = now().toLocalDate()
        val days = streakSnapshot().days
        return (6L downTo 0L).associate { offset ->
            val date = today.minusDays(offset)
            date to (days[date]?.status ?: DayStatus.REST)
        }
    }

    /** 本人の確認待ちの提案。期限が切れていれば null。 */
    fun waitingProposal(): WaitingProposal? = proposalHistory().firstOrNull {
        it.status == ProposalStatus.waiting_user
    }?.let { WaitingProposal(it.id, it.key, it.oldValue.orEmpty(), it.value, it.reason) }

    /** 手動変更を含む全提案。期限も読み取り時点まで反映する。 */
    fun proposalHistory(): List<Proposal> = store.locked {
        val history = store.proposals
        val reviewed = rules.review(settings, history, clock.instant())
        if (reviewed != history) store.saveProposals(reviewed)
        reviewed
    }

    /** ローカルの日付別記録を新しい順で返す。Health Connect 由来の行の判定欄は空。 */
    fun dailyRecords(): List<DayRecord> = store.locked { snapshotRecords() }

    /** 日付の眠気（1〜5）を記録する。起床記録がまだない日にも入力できる。 */
    fun recordSleepiness(date: LocalDate, value: Int) {
        require(value in 1..5)
        require(date <= now().toLocalDate())
        store.locked {
            val records = store.records.toMutableMap()
            records[date] = (records[date] ?: DayRecord(date)).copy(sleepiness = value)
            store.saveRecords(records.values)
        }
        WakeSync.request(context)
    }

    /**
     * 手動で設定する。範囲と曜日間の時刻差を検証する。
     * 健康ルールの設定項目に変更があれば、変更した項目ごとに承認済みの履歴を記録する。
     */
    fun updateSettings(updated: AlarmSettings): ChangeResult {
        val result = store.locked {
            rules.validateSettings(updated, manual = true)?.let { return@locked ChangeResult.Rejected(it) }
            val previous = settings
            val instant = clock.instant()
            val manualChanges = SettingRule.entries.mapNotNull { rule ->
                val old = rule.value(previous)
                val new = rule.value(updated)
                if (old == new) null else Proposal(
                    id = "user-${UUID.randomUUID()}", createdAt = instant, proposer = "user",
                    key = rule.key, value = new, reason = "本人による手動設定",
                    status = ProposalStatus.accepted, decidedAt = instant, oldValue = old
                )
            }
            applySettings(updated, store.proposals + manualChanges)
        }
        if (result is ChangeResult.Applied) WakeSync.request(context)
        return result
    }

    /** 確認待ちの案を現在の設定と履歴で再検証し、問題がなければ反映する。 */
    fun approve(id: String): ChangeResult = decide(id, ProposalStatus.accepted)

    /** 確認待ちの案を本人の判断で見送る。 */
    fun decline(id: String): ChangeResult = decide(id, ProposalStatus.declined)

    /** 承認済みの変更を元に戻す。同じ項目に後続の変更がある場合は理由を返す。 */
    fun revert(id: String): ChangeResult = decide(id, ProposalStatus.reverted)

    private fun decide(id: String, target: ProposalStatus): ChangeResult {
        val result = store.locked {
            val history = proposalHistory()
            val proposal = history.find { it.id == id }
                ?: return@locked ChangeResult.Rejected("提案が見つかりません。")
            val instant = clock.instant()
            val expected = if (target == ProposalStatus.reverted) ProposalStatus.accepted else ProposalStatus.waiting_user
            if (proposal.status != expected) {
                return@locked ChangeResult.Rejected(proposal.resultReason ?: "この提案は操作できません。")
            }
            fun transition(status: ProposalStatus, reason: String? = null) =
                history.map { if (it.id == id) it.copy(status = status, decidedAt = instant, resultReason = reason) else it }
            if (target == ProposalStatus.declined) {
                store.saveProposals(transition(target))
                return@locked ChangeResult.Applied
            }

            val rule = SettingRule.entries.firstOrNull { it.key == proposal.key }
                ?: return@locked ChangeResult.Rejected("未知の設定項目です。")
            if (target == ProposalStatus.accepted) {
                rules.rejection(settings, proposal, history, instant)?.let { reason ->
                    store.saveProposals(transition(ProposalStatus.rejected_rule, reason))
                    return@locked ChangeResult.Rejected(reason)
                }
                val updated = checkNotNull(rule.apply(settings, proposal.value))
                val accepted = transition(target).map {
                    if (it.id == id) it.copy(oldValue = rule.value(settings)) else it
                }
                return@locked applySettings(updated, accepted)
            }

            if (history.any {
                    it.id != id && it.key == proposal.key && it.status == ProposalStatus.accepted &&
                        it.decidedAt != null && proposal.decidedAt != null && it.decidedAt > proposal.decidedAt
                } || rule.apply(settings, proposal.value)?.let(rule::value) != rule.value(settings)
            ) return@locked ChangeResult.Rejected("この項目は承認後に変更されています。")

            val previous = proposal.oldValue?.let { rule.apply(settings, it) }
                ?: return@locked ChangeResult.Rejected("変更前の設定値が見つかりません。")
            rules.validateSettings(previous, manual = true)?.let { return@locked ChangeResult.Rejected(it) }
            applySettings(previous, transition(target))
        }
        WakeSync.request(context)
        return result
    }

    internal fun mergeProposals(remote: List<Proposal>) = store.locked {
        val local = store.proposals
        val merged = (remote + local).associateBy { it.id }
        val reviewed = rules.review(settings, merged.values, clock.instant())
        if (local != reviewed) store.saveProposals(reviewed)
    }

    internal fun sheetPayload(activity: ActivitySnapshot, now: ZonedDateTime): JSONObject? = store.locked {
        if (activity.sessions != GymLog(context).sessions()) return@locked null
        val history = proposalHistory()
        val today = now.toLocalDate()
        val records = snapshotRecords().associateBy { it.date }
        val exercise = sheetActivityDays(activity, today, now.zone)
        val gym = activity.sessions.groupBy { it.start.atZone(now.zone).toLocalDate() }
        val activitySettings = ActivityStore(context)
        val dates = records.keys + activity.walk.keys + activity.steps.keys + gym.keys
        val log = dates.sortedDescending().map { date ->
            val sessions = gym[date].orEmpty()
            val day = records[date] ?: DayRecord(date)
            day.toJson().apply {
                if (date <= today) {
                    put("gym_count", if (sessions.any { it.minutes >= GymRules.MIN_SESSION_MIN }) 1 else 0)
                    put("gym_min", sessions.sumOf { it.minutes })
                    put("gym_start", sessions.minOfOrNull { it.start }?.toString() ?: JSONObject.NULL)
                    put("gym_end", sessions.maxOfOrNull { it.end }?.toString() ?: JSONObject.NULL)
                    put("gym_end_estimated", sessions.takeIf { it.isNotEmpty() }?.any { it.estimated } ?: JSONObject.NULL)
                }
                exercise[date]?.let { activityDay ->
                    put("steps_day", activity.steps[date] ?: JSONObject.NULL)
                    put("active_min", activityDay.activeMin ?: JSONObject.NULL)
                    put("week_mode", activitySettings.mode(ActivityRules.monday(date)).name.lowercase())
                    put("week_active_min", activityDay.weekActiveMin ?: JSONObject.NULL)
                }
            }
        }
        WakeSheet.payload(settings, log, history, WakeSheet.guide(context, store.sheetUrl))
    }

    private fun applySettings(updated: AlarmSettings, history: List<Proposal>): ChangeResult {
        val schedule = AlarmSchedule(context)
        if (updated.enabled && !schedule.reschedule(updated)) {
            return ChangeResult.Rejected("アラームを予約できませんでした。アラームの権限を確認してください。")
        }
        store.saveSettings(updated, history, now().toLocalDate())
        if (!updated.enabled) {
            schedule.cancelAll()
            if (store.session != null) {
                store.clearSession()
                context.stopService(android.content.Intent(context, WakeService::class.java))
            }
        }
        WidgetUpdater.update(context)
        return ChangeResult.Applied
    }

    private fun streakSnapshot(): StreakResult = store.locked { calculateStreak(store.records) }

    private fun calculateStreak(records: Map<LocalDate, DayRecord>): StreakResult {
        val now = now()
        val today = now.toLocalDate()
        val history = java.util.TreeMap(store.enableHistory)
        // 正午まではリカバリー散歩で取り返せるので、今日の判定は正午で締める。
        val todayClosed = !now.toLocalTime().isBefore(RECOVERY_DEADLINE)
        return StreakCalculator.calculate(checkNotNull(store.firstDate), today, records, todayClosed) { date ->
            history.floorEntry(date)?.value == true
        }
    }

    private fun snapshotRecords(): List<DayRecord> {
        val records = store.records
        val streak = calculateStreak(records)
        return (records.keys + streak.days.keys).mapNotNull { date ->
            val day = streak.days[date]
            val record = records[date] ?: when (day?.status) {
                DayStatus.FAILURE, DayStatus.PROTECTED -> DayRecord(date, success = false)
                DayStatus.REST -> DayRecord(date)
                else -> return@mapNotNull null
            }
            if (record.source != "app" || day == null || day.status == DayStatus.FUTURE) record
            else record.copy(
                success = record.success ?: if (day.status == DayStatus.REST) null else false,
                freezeUsed = day.status == DayStatus.PROTECTED,
                streak = day.streak
            )
        }.sortedByDescending { it.date }
    }

    private fun now(): ZonedDateTime = clock.instant().atZone(java.time.ZoneId.systemDefault())
}
