package com.wakesteps

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** 週の気分。幅は `T` = [ActivityRules.WEEKLY_TARGET] に対する倍率。 */
enum class WeekMode(val label: String, val low: Double, val high: Double) {
    LIGHT("軽め", 0.6, 1.0),
    NORMAL("ふつう", 1.0, 1.5),
    HARD("がっつり", 1.5, 2.0);

    fun range(target: Int): IntRange = (target * low).toInt()..(target * high).toInt()
}

/** 曜日ごとのジムの予定。 */
enum class PlanDay { GO, RESERVE, OFF;
    fun next(): PlanDay = entries[(ordinal + 1) % entries.size]
}

data class DayActivity(val date: LocalDate, val walkMin: Int, val gymMin: Int, val gym: Boolean) {
    val total: Int get() = walkMin + gymMin
}

data class ActivityWeek(
    val monday: LocalDate,
    val mode: WeekMode,
    val range: IntRange,
    val days: List<DayActivity>,
    val plan: Map<DayOfWeek, PlanDay>
) {
    val total: Int get() = days.sumOf { it.total }
    val walkMin: Int get() = days.sumOf { it.walkMin }
    val gymMin: Int get() = days.sumOf { it.gymMin }
    val gymDays: Int get() = days.count { it.gym }
    val plannedGym: Int get() = plan.values.count { it == PlanDay.GO }
}

/**
 * ホームに出す「ここ7日の運動」。今日を含む直近7日の合計を、今週の気分の幅と比べる。
 * [recordedDays] は7日のうち記録を始めてからの日数（7未満なら「記録 ◯日分」と添える）。
 * [stepsMissing] は Health Connect から歩数を読めなかったとき（合計はジムの分だけになる）。
 */
data class RecentActivity(val total: Int, val range: IntRange, val recordedDays: Int, val stepsMissing: Boolean = false)

/** 4週の流れ。[sleepiness] は、よく動いた週とそうでない週の朝の眠気の平均（データが足りなければ null）。 */
data class ActivityTrend(val weeks: List<Int>, val average: Int?, val sleepiness: Pair<Double, Double>?)

/** 週の活動の計算。端末に依存しないので単体テストできる。 */
object ActivityRules {
    /** `weekly_active_min` の初期値。設定に入れるまでは固定。 */
    const val WEEKLY_TARGET = 150
    /** 1分100歩以上を中強度の歩行として数える。 */
    const val ACTIVE_CADENCE = 100L

    val DEFAULT_PLAN: Map<DayOfWeek, PlanDay> = DayOfWeek.entries.associateWith {
        when (it) {
            DayOfWeek.TUESDAY, DayOfWeek.THURSDAY -> PlanDay.GO
            DayOfWeek.SATURDAY -> PlanDay.RESERVE
            else -> PlanDay.OFF
        }
    }

    fun monday(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** その日の歩行の活動分。ジムの時間帯の分は、ジムとして数えるので除く。 */
    fun walkMinutes(perMinute: List<Long>, dayStart: Instant, gym: List<GymSession>): Int =
        perMinute.indices.count { i ->
            if (perMinute[i] < ACTIVE_CADENCE) return@count false
            val minute = dayStart.plusSeconds(i * 60L)
            gym.none { minute >= it.start && minute < it.end }
        }

    fun day(date: LocalDate, walkMin: Int, sessions: List<GymSession>, zone: ZoneId): DayActivity {
        val today = sessions.filter { it.start.atZone(zone).toLocalDate() == date }
        return DayActivity(
            date, walkMin, today.sumOf { it.minutes }.toInt(),
            today.any { it.minutes >= GymRules.MIN_SESSION_MIN }
        )
    }

    internal fun staleWalkDates(
        dates: Set<LocalDate>,
        previous: List<GymSession>,
        current: List<GymSession>,
        zone: ZoneId
    ): Set<LocalDate> {
        val changed = (previous - current.toSet()) + (current - previous.toSet())
        return dates.filterTo(mutableSetOf()) { date ->
            val start = date.atStartOfDay(zone).toInstant()
            val end = date.plusDays(1).atStartOfDay(zone).toInstant()
            changed.any { it.start < end && it.end > start }
        }
    }

    /**
     * 今日を含む直近7日の合計。暦の週ではなく毎日1日ずつずらすので、月曜に0へ戻らない。
     * [firstDate] より前の日は記録がないものとして日数に数えない。
     */
    fun recent(days: List<DayActivity>, today: LocalDate, range: IntRange, firstDate: LocalDate?): RecentActivity {
        val from = today.minusDays(6)
        val total = days.filter { it.date in from..today }.sumOf { it.total }
        val start = maxOf(from, firstDate ?: from)
        val recorded = if (start > today) 0 else (java.time.temporal.ChronoUnit.DAYS.between(start, today) + 1).toInt()
        return RecentActivity(total, range, recorded)
    }

    /**
     * 進み具合の伝え方。進みが半分に満たないうちはここまでの量を、半分を超えたら残りを伝える
     * （小さいほうに目を向けると動機が高まる：Koo & Fishbach の small-area hypothesis）。
     */
    fun progressLine(week: ActivityWeek): String {
        val low = week.range.first
        val high = week.range.last
        return when {
            week.total > high -> "幅を超えて動けた"
            week.total >= low -> "今週の幅に届いた"
            week.total == 0 -> "今週はこれから"
            week.total * 2 < low -> "今週ここまで ${week.total}分"
            else -> "あと ${low - week.total}分で幅に届く"
        }
    }

    /**
     * 直近4週（今週を除く）の合計と平均。よく動いた週（平均以上）とそうでない週の、朝の眠気の平均も比べる。
     * 比べるのは、4週そろっていて、両方の側に眠気の記録があるときだけ。
     */
    fun trend(weekTotals: List<Int>, sleepinessByWeek: List<List<Int>>): ActivityTrend {
        if (weekTotals.isEmpty()) return ActivityTrend(emptyList(), null, null)
        val average = weekTotals.average().toInt()
        if (weekTotals.size < 4) return ActivityTrend(weekTotals, average, null)
        val active = weekTotals.indices.filter { weekTotals[it] >= average }.flatMap { sleepinessByWeek.getOrElse(it) { emptyList() } }
        val quiet = weekTotals.indices.filter { weekTotals[it] < average }.flatMap { sleepinessByWeek.getOrElse(it) { emptyList() } }
        val sleepiness = if (active.isNotEmpty() && quiet.isNotEmpty()) active.average() to quiet.average() else null
        return ActivityTrend(weekTotals, average, sleepiness)
    }

    fun encodePlan(plan: Map<DayOfWeek, PlanDay>): String =
        DayOfWeek.entries.joinToString(",") { "${it.name.take(3).lowercase()}:${plan[it]?.name?.lowercase() ?: "off"}" }

    fun decodePlan(text: String?): Map<DayOfWeek, PlanDay> {
        if (text.isNullOrBlank()) return DEFAULT_PLAN
        val parsed = text.split(',').mapNotNull { pair ->
            val (day, value) = pair.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
            val dow = DayOfWeek.entries.firstOrNull { it.name.take(3).equals(day, true) } ?: return@mapNotNull null
            val plan = PlanDay.entries.firstOrNull { it.name.equals(value, true) } ?: return@mapNotNull null
            dow to plan
        }.toMap()
        return DayOfWeek.entries.associateWith { parsed[it] ?: PlanDay.OFF }
    }

    fun encodeMinutes(map: Map<LocalDate, Int>): String = map.entries.sortedBy { it.key }.joinToString(";") { "${it.key}=${it.value}" }

    fun decodeMinutes(text: String?): Map<LocalDate, Int> = text.orEmpty().split(';').mapNotNull { pair ->
        val (date, value) = pair.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
        val parsed = runCatching { LocalDate.parse(date) }.getOrNull() ?: return@mapNotNull null
        parsed to (value.toIntOrNull() ?: return@mapNotNull null)
    }.toMap()
}

/** 週の気分・ジムの予定・確定した日の歩行の活動分を端末保護ストレージに保存する。 */
class ActivityStore(context: Context) {
    private val store = WakeStore(context)
    private val preferences = store.preferences

    var plan: Map<DayOfWeek, PlanDay>
        get() = ActivityRules.decodePlan(preferences.getString(PLAN, null))
        set(value) { preferences.edit().putString(PLAN, ActivityRules.encodePlan(value)).apply() }

    /** その週の気分。選んでいなければ、それより前に選んだ最後の気分を引き継ぐ（初回は「ふつう」）。 */
    fun mode(monday: LocalDate): WeekMode {
        val saved = ActivityRules.decodeMinutes(preferences.getString(MODES, null))
        val key = saved.keys.filter { it <= monday }.maxOrNull() ?: return WeekMode.NORMAL
        return WeekMode.entries.getOrElse(saved.getValue(key)) { WeekMode.NORMAL }
    }

    fun setMode(monday: LocalDate, mode: WeekMode) = store.locked {
        val saved = ActivityRules.decodeMinutes(preferences.getString(MODES, null)) + (monday to mode.ordinal)
        preferences.edit().putString(MODES, ActivityRules.encodeMinutes(saved)).apply()
    }

    /** 日付が変わって確定した日の歩行の活動分。当日分はここに入れない。 */
    val walkMinutes: Map<LocalDate, Int> get() = ActivityRules.decodeMinutes(preferences.getString(WALK, null))
    internal val dailySteps: Map<LocalDate, Int> get() = ActivityRules.decodeMinutes(preferences.getString(STEPS, null))

    internal fun saveDays(walk: Map<LocalDate, Int>, steps: Map<LocalDate, Int>, from: LocalDate, today: LocalDate) {
        val editor = preferences.edit()
        val previousWalk = walkMinutes
        val previousSteps = dailySteps
        val newWalk = (previousWalk + walk).filterKeys { it >= from && it < today }
        val newSteps = (previousSteps + steps).filterKeys { it >= from && it < today }
        if (newWalk != previousWalk) editor.putString(WALK, ActivityRules.encodeMinutes(newWalk))
        if (newSteps != previousSteps) editor.putString(STEPS, ActivityRules.encodeMinutes(newSteps))
        if (newWalk != previousWalk || newSteps != previousSteps) editor.apply()
    }

    internal fun invalidateGymDays(
        editor: SharedPreferences.Editor,
        previous: List<GymSession>,
        current: List<GymSession>
    ) {
        if (previous == current) return
        val cached = walkMinutes
        val stale = ActivityRules.staleWalkDates(cached.keys, previous, current, ZoneId.systemDefault())
        editor.putString(WALK, ActivityRules.encodeMinutes(cached - stale)).remove(RECENT)
    }

    /**
     * 最後に数えた「ここ7日の運動」。Health Connect を読み終わるまでの間、ホームにすぐ出すために使う。
     * 数えた日と違う日なら7日の範囲がずれているので返さない。
     */
    fun cachedRecent(today: LocalDate): RecentActivity? {
        val parts = preferences.getString(RECENT, null)?.split(',') ?: return null
        if (parts.size != 6 || parts[0] != today.toString()) return null
        val numbers = parts.drop(1).take(4).map { it.toIntOrNull() ?: return null }
        return RecentActivity(numbers[0], numbers[1]..numbers[2], numbers[3], parts[5] == "1")
    }

    fun saveRecent(today: LocalDate, recent: RecentActivity) {
        val text = listOf(today, recent.total, recent.range.first, recent.range.last, recent.recordedDays,
            if (recent.stepsMissing) 1 else 0).joinToString(",")
        preferences.edit().putString(RECENT, text).apply()
    }

    private companion object {
        const val RECENT = "recent_activity"
        const val PLAN = "gym_plan"
        const val MODES = "week_modes"
        const val WALK = "walk_minutes"
        const val STEPS = "daily_steps"
    }
}

internal data class ActivitySnapshot(
    val from: LocalDate,
    val running: Instant?,
    val sessions: List<GymSession>,
    val walk: Map<LocalDate, Int>,
    val steps: Map<LocalDate, Int>
)

/** ホームと同期で同じ活動分を使う。ジム記録が読取中に変わったときは新しい記録で集計し直す。 */
internal suspend fun loadActivity(
    context: Context,
    today: LocalDate,
    zone: ZoneId,
    requireBackground: Boolean = false
): ActivitySnapshot {
    val store = WakeStore(context)
    val activity = ActivityStore(context)
    val gym = GymLog(context)
    val monday = ActivityRules.monday(today)
    val firstMonday = ActivityRules.monday(store.firstDate ?: today)
    val from = maxOf(monday.minusWeeks(4), firstMonday)
    val keepFrom = monday.minusWeeks(8)
    val client = healthClient(context, requireBackground)?.takeIf { it.hasStepPermissions(requireBackground) }
    while (true) {
        coroutineContext.ensureActive()
        val cached = store.locked {
            ActivitySnapshot(from, gym.running(zone = zone), gym.sessions(), activity.walkMinutes, activity.dailySteps)
        }
        val walk = mutableMapOf<LocalDate, Int>()
        val steps = mutableMapOf<LocalDate, Int>()
        val dates = generateSequence(from) { it.plusDays(1) }.takeWhile { it <= today }.toSet() +
            (cached.steps.keys - cached.walk.keys).filter { it >= keepFrom && it < from }
        if (client != null) for (date in dates.sorted()) {
            coroutineContext.ensureActive()
            if (date == today || date !in cached.walk || date !in cached.steps) {
                val start = date.atStartOfDay(zone).toInstant()
                val end = minOf(date.plusDays(1).atStartOfDay(zone).toInstant(), Instant.now())
                client.stepsPerMinute(start, end)?.let { perMinute ->
                    walk[date] = ActivityRules.walkMinutes(perMinute, start, cached.sessions)
                    steps[date] = perMinute.sum().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                }
            }
        }
        val snapshot = store.locked {
            if (cached.sessions != gym.sessions()) return@locked null
            activity.saveDays(walk, steps, from = keepFrom, today = today)
            cached.copy(walk = activity.walkMinutes + walk, steps = activity.dailySteps + steps)
        }
        if (snapshot != null) return snapshot
    }
}
