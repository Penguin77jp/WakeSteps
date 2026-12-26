package com.wakesteps

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale

/** ホーム画面ウィジェットの表示。朝（アラームの鳴り始めから外歩きの達成か正午まで）・昼（起床〜18時）・夜で自動で切り替わる。 */
internal enum class WidgetMode { MORNING, DAY, NIGHT }

internal enum class DotKind { SUCCESS, PROTECT, SOFT }

internal data class WidgetModel(
    val mode: WidgetMode,
    // 朝
    val wokeAt: LocalTime?,
    /** 4x2 の見出しの下の行。達成の締め切り、過ぎたら起床時刻。 */
    val morningSub: String,
    val minutes: Int,
    val target: Int,
    val done: Set<MorningStep>,
    val nextLabel: String,
    // 昼
    val dayBig: String,
    val dayUnit: String?,
    val dayCaption: String?,
    val totalText: String?,
    val dots: List<Pair<String, DotKind>>,
    val todayWalk: String?,
    val nextWakeLabel: String?,
    // 夜
    val nightTitle: String,
    val nightTime: String?,
    val bedtime: String?,
    val streakText: String?,
    /** 許可などが外れているときの一言。昼と夜の補足の行と入れ替える。 */
    val setup: String?,
    /** 次に表示を切り替える時刻。 */
    val nextSwitch: ZonedDateTime
)

internal object WidgetRules {
    private val NOON = RECOVERY_DEADLINE
    private val EVENING = LocalTime.of(18, 0)

    /** 外歩き中なら朝、起床時刻から18時までなら昼（ホームのテーマと同じ判断）、それ以外は夜。 */
    fun mode(now: ZonedDateTime, wake: LocalTime, phaseActive: Boolean): WidgetMode = when {
        phaseActive -> WidgetMode.MORNING
        now.toLocalTime() >= wake && now.toLocalTime() < EVENING -> WidgetMode.DAY
        else -> WidgetMode.NIGHT
    }

    /** 外歩きの判定が今日の正午前なら進行中。 */
    fun phaseActive(phase: OutdoorPhase?, now: ZonedDateTime): Boolean =
        phase != null && phase.date == now.toLocalDate() && now.toLocalTime() < NOON

    /** 起床アラームのセッションが今日の正午前なら進行中。 */
    fun sessionActive(session: WakeSession?, now: ZonedDateTime): Boolean =
        session != null && session.date == now.toLocalDate() && now.toLocalTime() < NOON

    /** 表示が変わりうる次の時刻：0時・起床時刻・正午（連続の確定）・18時と、朝の締め切り [deadline]。 */
    fun nextSwitch(now: ZonedDateTime, wakeOf: (LocalDate) -> LocalTime, deadline: ZonedDateTime? = null): ZonedDateTime {
        val today = now.toLocalDate()
        val daily = listOf(today, today.plusDays(1)).flatMap { date ->
            listOf(LocalTime.MIDNIGHT, wakeOf(date), NOON, EVENING).map { date.atTime(it).atZone(now.zone) }
        }
        return (daily + listOfNotNull(deadline)).filter { it.isAfter(now) }.minBy { it.toInstant() }
    }

    /** 昼の大きい数字。連続が1日以上なら連続日数、0なら合計日数を大きく出し「日連続」は出さない。 */
    fun dayHead(streak: Int, total: Int): Triple<String, String?, String?> =
        if (streak > 0) Triple("$streak", "日連続", "合計") else Triple("$total", "日", "合計")

    fun dot(status: DayStatus): DotKind = when (status) {
        DayStatus.SUCCESS -> DotKind.SUCCESS
        DayStatus.PROTECTED -> DotKind.PROTECT
        else -> DotKind.SOFT
    }

    fun dayLabel(date: LocalDate): String = date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.JAPAN)

    fun clock(time: LocalTime) = "%d:%02d".format(time.hour, time.minute)

    fun build(
        now: ZonedDateTime,
        settings: AlarmSettings,
        phase: OutdoorPhase?,
        streak: Int,
        total: Int,
        week: List<Pair<String, DayStatus>>,
        today: DayRecord?,
        nextWake: ZonedDateTime?,
        done: Set<MorningStep> = emptySet(),
        needsSetup: Boolean = false,
        session: WakeSession? = null
    ): WidgetModel {
        val waking = session?.takeIf { sessionActive(it, now) }
        val active = waking != null || phaseActive(phase, now)
        val mode = mode(now, settings.wakeTime(now.toLocalDate()), active)
        val (big, unit, caption) = dayHead(streak, total)
        val next = nextWake?.takeIf { settings.enabled }
        // 明日を鳴らさないと決めた夜は、その次の朝を「明日の朝」として出さない。
        val nextMorning = next?.takeIf { it.toLocalDate() <= now.toLocalDate().plusDays(1) }
        val wokeAt = phase?.since?.atZone(now.zone)?.toLocalTime()
        val deadline = (waking?.let { it.date to it.scheduledAt(now.zone) } ?: phase?.takeIf { active }?.let { it.date to it.scheduled })
            ?.let { (date, scheduled) -> openDeadline(date, scheduled, now.zone, now.toInstant()) }?.atZone(now.zone)
        return WidgetModel(
            mode = mode,
            wokeAt = wokeAt,
            morningSub = deadline?.let { Coach.deadlineText(it.toLocalTime()) }
                ?: wokeAt?.let { "${clock(it)} 起床" }.orEmpty(),
            minutes = phase?.minutes ?: waking?.walked ?: 0,
            target = phase?.target ?: settings.outdoorMin,
            done = done,
            nextLabel = "次は" + Coach.stepLabel(MorningRoutine.next(done) ?: MorningStep.OUTSIDE),
            dayBig = big, dayUnit = unit, dayCaption = caption,
            // 連続が0のときは合計をすでに大きく出しているので、右上の合計は出さない。
            totalText = if (streak > 0) "${total}日" else null,
            dots = week.map { (label, status) -> label to dot(status) },
            todayWalk = today?.takeIf { it.outdoorReachedAt != null }?.let { "今朝 ${it.outdoorMinutes ?: 0}分" },
            nextWakeLabel = next?.let { "次は ${dayLabel(it.toLocalDate())} ${clock(it.toLocalTime())}" },
            nightTitle = when {
                nextMorning == null -> "明日はお休み"
                nextMorning.toLocalDate() == now.toLocalDate() -> "今朝"
                else -> "明日の朝"
            },
            nightTime = nextMorning?.let { clock(it.toLocalTime()) },
            // 就寝の目安は、スマホを置く目標（起床 − 目標までの分数）。就寝リマインダーの30分後。
            bedtime = nextMorning?.let { clock(it.minusMinutes(settings.phoneLead.toLong()).toLocalTime()) },
            streakText = if (streak > 0) "${streak}日連続" else null,
            // 朝の外歩き中は、歩き終えることを優先して出さない。
            setup = SETUP_NEEDED.takeIf { needsSetup && mode != WidgetMode.MORNING },
            nextSwitch = nextSwitch(now, { settings.wakeTime(it) }, deadline)
        )
    }
}

/**
 * ウィジェットの大きさの選び方。高さが [fullHeight] に満たないときは、大事な情報だけの小さい表示にする。
 * 小さい表示は最小の高さ（110dp）に収まる。
 */
internal object WidgetSize {
    const val MIN = 110f
    const val WIDE = 250f

    /** 全部を切れずに出せる高さ（dp）。固定の部分に、文字の行（sp の約1.2倍 × 文字の大きさの設定）を足した値。 */
    fun fullHeight(mode: WidgetMode, wide: Boolean, fontScale: Float): Float {
        fun line(sp: Int) = sp * 1.2f * fontScale
        return when (mode) {
            WidgetMode.MORNING ->
                if (wide) 32 + maxOf(44f, line(32)) + 18 + 8 + 32 + line(11) + 6
                else 32 + 92 + 4 + line(12) + 4
            WidgetMode.DAY ->
                if (wide) 32 + line(38) + 22 + line(11) + line(12) + 6
                else 32 + 34 + line(34) + line(13) + line(12) + 8
            WidgetMode.NIGHT -> 90 + line(14) + line(12)
        }
    }

    fun full(mode: WidgetMode, wide: Boolean, heightDp: Int, fontScale: Float): Boolean =
        heightDp >= fullHeight(mode, wide, fontScale)
}
