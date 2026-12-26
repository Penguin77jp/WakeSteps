package com.wakesteps

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.abs

data class AlarmSettings(
    val enabled: Boolean = false,
    val time: LocalTime = LocalTime.of(7, 0),
    val interval: Int = 5,
    val soundUri: String? = null,
    val weekendTime: LocalTime = LocalTime.of(7, 30),
    val sleepWindow: Int = 480,
    val outdoorMin: Int = 10,
    /** スマホを置く目標を、起床の何分前に置くか。390分から15分ずつ、布団にいる時間まで伸びる。 */
    val phoneLead: Int = PhoneTarget.START,
    /** 起床時刻を週に15分ずつ自動で早める。 */
    val autoAdvance: Boolean = true,
    /** 前もって「この日は鳴らさない」と決めた日。過ぎた日も、連続日数の判定のために残す。 */
    val skips: Set<LocalDate> = emptySet()
) {
    fun wakeTime(date: LocalDate): LocalTime = if (date.isWeekend) weekendTime else time

    /** 次に鳴る起床。鳴らさないと決めた日は飛ばす。 */
    fun nextWake(now: ZonedDateTime): ZonedDateTime = nextEvent(now) { it }

    /** これから来る、鳴らさないと決めた起床。なければ null。 */
    fun skippedWake(now: ZonedDateTime): ZonedDateTime? =
        skips.map { it.atTime(wakeTime(it)).atZone(now.zone) }.filter { it.isAfter(now) }.minByOrNull { it.toInstant() }

    /** 就寝リマインダーは、スマホを置く目標の30分前。 */
    fun nextBedtimeReminder(now: ZonedDateTime): ZonedDateTime =
        nextEvent(now) { it.minusMinutes(phoneLead.toLong() + 30) }

    private fun nextEvent(now: ZonedDateTime, event: (ZonedDateTime) -> ZonedDateTime): ZonedDateTime {
        var date = now.toLocalDate()
        while (true) {
            val candidate = event(date.atTime(wakeTime(date)).atZone(now.zone))
            if (date !in skips && candidate.isAfter(now)) return candidate
            date = date.plusDays(1)
        }
    }
}

internal val LocalDate.isWeekend: Boolean
    get() = dayOfWeek == DayOfWeek.SATURDAY || dayOfWeek == DayOfWeek.SUNDAY

enum class ProposalStatus {
    pending, rejected_rule, waiting_user, accepted, declined, expired, reverted
}

data class Proposal(
    val id: String,
    val createdAt: Instant,
    val proposer: String,
    val key: String,
    val value: String,
    val reason: String,
    val status: ProposalStatus = ProposalStatus.pending,
    val decidedAt: Instant? = null,
    val resultReason: String? = null,
    val oldValue: String? = null
)

enum class SettingRule(
    val key: String,
    val min: String,
    val max: String,
    val stepLimit: String,
    val rationale: String
) {
    WEEKDAY("wake_weekday", "05:00", "11:00", "±15分", "体内時計は少しずつしかずらせないため"),
    WEEKEND("wake_weekend", "wake_weekday − 60分", "wake_weekday ＋ 60分", "±15分", "休日の寝坊による時差ボケ（ソーシャルジェットラグ）を防ぐ"),
    SLEEP("sleep_window_min", "450", "540", "±15分", "成人の推奨睡眠は7時間以上。床にいる時間で確保する"),
    OUTDOOR("outdoor_min", "5", "30", "±5分", "朝の屋外の光を10分ほど浴びるのが体内時計を整える目安"),
    REALARM("realarm_min", "2", "10", "制限なし", "間隔が長いと二度寝に入るため");

    fun value(settings: AlarmSettings): String = when (this) {
        WEEKDAY -> settings.time.toString()
        WEEKEND -> settings.weekendTime.toString()
        SLEEP -> settings.sleepWindow.toString()
        OUTDOOR -> settings.outdoorMin.toString()
        REALARM -> settings.interval.toString()
    }

    fun apply(settings: AlarmSettings, value: String): AlarmSettings? {
        if (this == WEEKDAY || this == WEEKEND) {
            if (!CLOCK.matches(value)) return null
            val time = runCatching { LocalTime.parse(value) }.getOrNull() ?: return null
            return if (this == WEEKDAY) settings.copy(time = time) else settings.copy(weekendTime = time)
        }
        val number = value.toIntOrNull() ?: return null
        return when (this) {
            SLEEP -> settings.copy(sleepWindow = number)
            OUTDOOR -> settings.copy(outdoorMin = number)
            REALARM -> settings.copy(interval = number)
            else -> error("時刻は先に処理します")
        }
    }

    private companion object {
        val CLOCK = Regex("[0-9]{2}:[0-9]{2}")
    }
}

val MANUAL_EARLIEST: LocalTime = LocalTime.of(4, 0)
val MANUAL_LATEST: LocalTime = LocalTime.of(11, 0)

/** 平日の時刻に合わせて、休日を±60分の範囲（ただし11:00まで）に収める。 */
fun AlarmSettings.withWeekendFollowing(): AlarmSettings =
    copy(weekendTime = weekendTime.coerceIn(time.minusHours(1), minOf(time.plusHours(1), MANUAL_LATEST)))

class RuleEngine {
    /**
     * 設定値の検証。AI の提案（[manual] = false）は平日 05:00〜11:00 に限る。
     * 本人の手動設定は 04:00〜11:00 まで認める。休日も11:00まで。
     */
    fun validateSettings(settings: AlarmSettings, manual: Boolean = false): String? = when {
        !manual && settings.time !in LocalTime.of(5, 0)..MANUAL_LATEST -> "平日の起床時刻は05:00〜11:00です。"
        manual && settings.time !in MANUAL_EARLIEST..MANUAL_LATEST -> "平日の起床時刻は04:00〜11:00で設定してください。"
        settings.weekendTime > MANUAL_LATEST -> "休日の起床時刻は11:00までです。"
        settings.time.second != 0 || settings.weekendTime.second != 0 ||
            settings.time.nano != 0 || settings.weekendTime.nano != 0 -> "起床時刻は分単位で設定してください。"
        abs(ChronoUnit.MINUTES.between(settings.time, settings.weekendTime)) > 60 ->
            "平日と休日の起床時刻の差は60分以内です。"
        settings.sleepWindow !in 450..540 -> "睡眠時間枠は450〜540分です。"
        settings.outdoorMin !in 5..30 -> "外歩きの目標は5〜30分です。"
        settings.interval !in 2..10 -> "再通知は2〜10分間隔です。"
        else -> null
    }

    fun rejection(settings: AlarmSettings, proposal: Proposal, history: Collection<Proposal>, now: Instant): String? {
        val rule = SettingRule.entries.find { it.key == proposal.key } ?: return "未知の設定項目です。"
        val updated = rule.apply(settings, proposal.value) ?: return "設定値を読み取れません。"
        validateSettings(updated)?.let { return it }
        if (rule.value(updated) == rule.value(settings)) return "現在の設定値と同じです。"
        val withinStep = when (rule) {
            SettingRule.WEEKDAY -> abs(ChronoUnit.MINUTES.between(settings.time, updated.time)) <= 15
            SettingRule.WEEKEND -> abs(ChronoUnit.MINUTES.between(settings.weekendTime, updated.weekendTime)) <= 15
            SettingRule.SLEEP -> abs(updated.sleepWindow - settings.sleepWindow) <= 15
            SettingRule.OUTDOOR -> abs(updated.outdoorMin - settings.outdoorMin) <= 5
            SettingRule.REALARM -> true
        }
        if (!withinStep) return "1回の変更幅（${rule.stepLimit}）を超えています。"
        val cutoff = now.minus(Duration.ofDays(7))
        if (history.any {
            it.status == ProposalStatus.accepted &&
                it.decidedAt?.let { date -> date > cutoff && date <= now } == true
        }) return "直近7日間に承認された変更があります。"
        return null
    }

    fun isExpired(proposal: Proposal, now: Instant): Boolean =
        proposal.status == ProposalStatus.waiting_user &&
            proposal.decidedAt?.let { now >= it.plus(Duration.ofDays(3)) } == true

    fun review(settings: AlarmSettings, proposals: Collection<Proposal>, now: Instant): List<Proposal> {
        val history = proposals.map {
            if (isExpired(it, now)) it.copy(
                status = ProposalStatus.expired, decidedAt = now, resultReason = "確認待ちから3日が経過しました。"
            ) else it
        }
        var waiting = history.any { it.status == ProposalStatus.waiting_user }
        return history.sortedWith(compareBy({ it.id.toLongOrNull() ?: Long.MAX_VALUE }, { it.id })).map { proposal ->
            if (proposal.status != ProposalStatus.pending) return@map proposal
            val reason = rejection(settings, proposal, history, now)
            when {
                reason != null -> proposal.copy(status = ProposalStatus.rejected_rule, decidedAt = now, resultReason = reason)
                waiting -> proposal
                else -> {
                    waiting = true
                    val rule = SettingRule.entries.first { it.key == proposal.key }
                    proposal.copy(status = ProposalStatus.waiting_user, decidedAt = now, oldValue = rule.value(settings))
                }
            }
        }
    }
}
