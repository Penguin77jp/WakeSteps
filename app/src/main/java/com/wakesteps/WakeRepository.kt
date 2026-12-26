package com.wakesteps

import android.content.Context
import org.json.JSONObject
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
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

    /** 現在の設定。進行中の起床セッションは開始時点の再通知間隔を使う。 */
    val settings: AlarmSettings get() = store.settings

    /** 現在の設定で次に鳴る予定の起床アラーム。無効時は null。 */
    val nextWake: ZonedDateTime? get() = settings.let { if (it.enabled) it.nextWake(now()) else null }

    /** 前もって鳴らさないと決めた、これから来る起床。なければ null。 */
    val skippedWake: ZonedDateTime? get() = settings.let { if (it.enabled) it.skippedWake(now()) else null }

    /** 次の就寝リマインダー。翌朝の曜日に対応し、起床アラームが無効なら null。 */
    val nextBedtimeReminder: ZonedDateTime?
        get() = settings.let { if (it.enabled) it.nextBedtimeReminder(now()) else null }

    /** 進行中の起床セッション（歩いて止める場合の進み、鳴動状態を含む）。 */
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

    /** リカバリー散歩をした [date] の連続が保護されるか。今日の判定が締まる前（正午まで）は、保護の残りから見込む。 */
    fun protects(date: LocalDate): Boolean {
        val snapshot = streakSnapshot()
        return when (snapshot.days[date]?.status) {
            DayStatus.PROTECTED -> true
            DayStatus.FUTURE -> snapshot.streak > 0 && snapshot.remainingProtections > 0
            else -> false
        }
    }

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

    /** 二度寝の自己申告。 */
    fun recordSleptAgain(date: LocalDate, value: Boolean) {
        store.locked {
            val records = store.records.toMutableMap()
            records[date] = (records[date] ?: DayRecord(date)).copy(sleptAgain = value)
            store.saveRecords(records.values)
        }
        context.getSystemService(android.app.NotificationManager::class.java).cancel(SLEPT_NOTIFICATION)
        WakeSync.request(context)
    }

    /** 休みにできる残り回数（今週）。 */
    val restLeftThisWeek: Int get() = restLeft(store)

    /** ホーム画面の自己申告カードを出すか。 */
    fun sleptAgainDue(): Boolean = SelfReport.due(
        store.locked { store.records[now().toLocalDate()] }, now().toLocalDate(), now().toLocalDateTime()
    )

    /** 直近7日の、スマホを最後に使ってから起きるまでの中央値（分）。3夜分に満たなければ null。 */
    fun sleepMedian(): Long? = SleepOpportunity.median(store.locked { store.records.values }, now().toLocalDate(), now().zone)

    /** まだ答えていない、眠った時刻の質問。 */
    internal fun sleepQuestion(now: ZonedDateTime): SleepQuestion? = SleepLog(context).question(now)

    internal fun answerSleep(question: SleepQuestion, answer: SleepAnswer) = SleepLog(context).answer(question, answer)

    /** 夜の声かけのオン・オフ。アプリの設定なので、すぐに反映し、健康ルールの履歴には残さない。 */
    var nightEnabled: Boolean
        get() = store.nightEnabled
        set(value) {
            store.nightEnabled = value
            NightService.sync(context)
        }

    /** 寝る準備と寝つきの時間の手動の値。null なら自動。 */
    var prepManual: Int?
        get() = store.prepManual
        set(value) { store.prepManual = value }

    fun prep(): Int = SleepLog(context).prep()

    /** 自動調整の最後の結果（設定画面だけに出す）。 */
    fun advanceNote(): String? = store.advanceResult?.split("|", limit = 3)?.takeIf { it.size == 3 }?.let { (date, kind, reason) ->
        val d = LocalDate.parse(date)
        "${d.monthValue}/${d.dayOfMonth} " + (if (kind == "advance") "早めました" else "据え置き") + "：$reason"
    }

    /**
     * 正午の見直し。起床時刻の自動調整（最初の14日は何もしない。そのあとは7日ごと）と、スマホを置く目標の見直し（3日ごと）。
     * 早めたときは、その日の新しい時刻（明日の起床）を返す。
     */
    internal fun noonReview(): LocalTime? {
        val zone = now().zone
        val today = now().toLocalDate()
        val advanced = store.locked {
            val start = store.advanceStart ?: today.also { store.saveAdvanceStart(it) }
            val current = settings
            if (current.enabled && current.autoAdvance && AutoAdvance.due(start, store.advanceEval, today)) {
                val instant = clock.instant()
                val recent = proposalHistory().any {
                    it.status == ProposalStatus.accepted && it.proposer != "auto" &&
                        it.decidedAt?.let { at -> at > instant.minus(java.time.Duration.ofDays(7)) && at <= instant } == true
                }
                val records = store.records
                val days = (7L downTo 1L).map { records[today.minusDays(it)] }
                val decision = AutoAdvance.decide(current.time, current.weekendTime, days, recent, zone)
                val updated = AutoAdvance.advanced(current)
                if (!decision.advance) {
                    store.saveAdvanceResult(today, false, decision.reason)
                    return@locked null
                }
                val changes = listOf(SettingRule.WEEKDAY, SettingRule.WEEKEND).mapNotNull { rule ->
                    val old = rule.value(current)
                    val new = rule.value(updated)
                    if (old == new) null else Proposal(
                        id = "auto-${UUID.randomUUID()}", createdAt = instant, proposer = "auto",
                        key = rule.key, value = new, reason = "自動で15分早めました。${decision.reason}",
                        status = ProposalStatus.accepted, decidedAt = instant, oldValue = old
                    )
                }
                if (changes.isEmpty() || rules.validateSettings(updated, manual = true) != null) {
                    store.saveAdvanceResult(today, false, "起床時刻を動かせませんでした。")
                    return@locked null
                }
                if (applySettings(updated, store.proposals + changes) !is ChangeResult.Applied) {
                    store.saveAdvanceResult(today, false, "アラームを予約できませんでした。")
                    return@locked null
                }
                store.saveAdvanceResult(today, true, decision.reason)
                updated.wakeTime(today.plusDays(1))
            } else null
        }
        reviewPhoneLead(today, zone)
        if (advanced != null) WakeSync.request(context)
        return advanced
    }

    private fun reviewPhoneLead(today: LocalDate, zone: java.time.ZoneId) = store.locked {
        val current = settings
        val last = store.phoneEval
        if (last == null) return@locked store.savePhoneLead(current.phoneLead, today)
        if (!PhoneTarget.due(last, today)) return@locked
        val records = store.records
        val nights = (2L downTo 0L).map { back ->
            val date = today.minusDays(back)
            val record = records[date]
            val wake = record?.scheduledWake ?: current.wakeTime(date)
            PhoneTarget.met(record?.phoneLastUse, date.atTime(wake).atZone(zone).toInstant(), current.phoneLead)
        }
        val next = PhoneTarget.next(current.phoneLead, current.sleepWindow, nights)
        store.savePhoneLead(next, today)
        if (next != current.phoneLead && current.enabled) {
            val schedule = AlarmSchedule(context)
            schedule.scheduleBedtime(settings)
            schedule.scheduleNight(settings)
        }
    }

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
            // オフにするとアラームも終わるので、鳴り始めてから起床が済むまでは変えさせない。
            if (!updated.enabled && store.session != null) return@locked ChangeResult.Rejected(Coach.ALARM_LOCKED)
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

    /** 次の起床を1回だけ鳴らさない。[date] は画面に出していた次の起床の日で、もう変わっていれば何もしない。 */
    fun skipWake(date: LocalDate): ChangeResult = changeSkips { current ->
        if (current.skippedWake(now()) != null || current.nextWake(now()).toLocalDate() != date) null else current.skips + date
    }

    /** 鳴らさないと決めた日を、鳴る前なら元に戻す。 */
    fun unskipWake(date: LocalDate): ChangeResult = changeSkips { current ->
        if (current.skippedWake(now())?.toLocalDate() != date) null else current.skips - date
    }

    private fun changeSkips(change: (AlarmSettings) -> Set<LocalDate>?): ChangeResult {
        val result = store.locked {
            val current = settings
            val skips = (if (current.enabled) change(current) else null)
                ?: return@locked ChangeResult.Rejected("次のアラームが変わっています。もう一度確かめてください。")
            // 起床・就寝リマインダー・夜の声かけの予約を、まとめて次の起床に合わせる。
            if (!AlarmSchedule(context).reschedule(current.copy(skips = skips))) return@locked ChangeResult.Rejected(CANNOT_SCHEDULE)
            store.saveSkips(skips)
            NightService.sync(context)
            WidgetUpdater.update(context)
            ChangeResult.Applied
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
                ?: return@locked ChangeResult.Rejected(
                    if (proposal.key == "wake_steps") "この項目は廃止されたため、操作できません。" else "未知の設定項目です。"
                )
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
        val nights = store.nights
        val dates = records.keys + activity.walk.keys + activity.steps.keys + gym.keys + nights.keys.filter { it <= today }
        val log = dates.sortedDescending().map { date ->
            val sessions = gym[date].orEmpty()
            val day = records[date] ?: DayRecord(date)
            SheetLog.row(
                day,
                night = nights[date],
                activeMin = exercise[date]?.activeMin,
                gymMin = if (date <= today) sessions.sumOf { it.minutes } else null,
                weekMode = exercise[date]?.let { activitySettings.mode(ActivityRules.monday(date)).name.lowercase() },
                zone = now.zone
            )
        }
        WakeSheet.payload(settings, log, history, WakeSheet.guide(context, store.sheetUrl), now)
    }

    private fun applySettings(changed: AlarmSettings, history: List<Proposal>): ChangeResult {
        // 画面の下書きが古くても、鳴らさない日はいまの値で予約する。
        val updated = changed.copy(skips = settings.skips)
        val schedule = AlarmSchedule(context)
        if (updated.enabled && !schedule.reschedule(updated)) {
            return ChangeResult.Rejected(CANNOT_SCHEDULE)
        }
        store.saveSettings(updated, history, now().toLocalDate())
        if (!updated.enabled) {
            schedule.cancelAll()
            if (store.session != null) {
                store.clearSession()
                context.stopService(android.content.Intent(context, WakeService::class.java))
            }
        } else {
            NightService.sync(context)
            SleepApi.sync(context)
        }
        WidgetUpdater.update(context)
        return ChangeResult.Applied
    }

    private fun streakSnapshot(): StreakResult = store.locked { calculateStreak(store.records) }

    private fun calculateStreak(records: Map<LocalDate, DayRecord>): StreakResult {
        val now = now()
        val today = now.toLocalDate()
        val history = java.util.TreeMap(store.enableHistory)
        val skips = settings.skips
        // 正午まではリカバリー散歩で取り返せるので、今日の判定は正午で締める。
        val todayClosed = !now.toLocalTime().isBefore(RECOVERY_DEADLINE)
        return StreakCalculator.calculate(checkNotNull(store.firstDate), today, records, todayClosed) { date ->
            history.floorEntry(date)?.value == true && date !in skips
        }
    }

    private fun snapshotRecords(): List<DayRecord> {
        val records = store.records
        val streak = calculateStreak(records)
        val skips = settings.skips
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
                wakeMethod = if (date in skips && record.alarmStartedAt == null) WakeMethod.SKIP else record.wakeMethod,
                streak = day.streak
            )
        }.sortedByDescending { it.date }
    }

    private fun now(): ZonedDateTime = clock.instant().atZone(java.time.ZoneId.systemDefault())

    private companion object {
        const val CANNOT_SCHEDULE = "アラームを予約できませんでした。アラームの権限を確認してください。"
    }
}
