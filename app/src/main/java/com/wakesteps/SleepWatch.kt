package com.wakesteps

import java.time.Duration
import java.time.Instant

/**
 * 二度寝の監視。起きている間は何もせず、歩数が止まったときだけ2段階で確認する。
 * 直近の起床から30分は厳しく（画面の状態を見ず、窓4分・1分おき）、そのあとは画面が消えたままのときだけ見る。
 * 判断は端末に依存しない関数にしてあり、単体テストできる。
 */
internal object SleepWatch {
    const val CHECK_MIN = 5L
    const val STILL_STEPS = 5L
    const val COOLDOWN_MIN = 10L
    const val CONFIRM_MIN = 3L
    const val WINDOW_MIN = 10L

    /** 直近の起床から30分は厳しく見る：窓4分・1分おきの確認・確認の待ちは2分。 */
    const val STRICT_MIN = 30L
    const val STRICT_WINDOW_MIN = 4L
    const val STRICT_CHECK_MIN = 1L
    const val STRICT_CONFIRM_MIN = 2L
    const val STRICT_WALK_STEPS = 20L

    fun strict(lastWake: Instant, now: Instant): Boolean = now < lastWake.plus(Duration.ofMinutes(STRICT_MIN))

    /**
     * 厳しく見る期間かどうか。数え始めは最初の起床ではなく、直近の起床（[OutdoorPhase.lastWake]）。
     * 二度寝で鳴らし直して起きたあとは、そこからまた30分見る。成功日の締め切りは予定時刻から、外歩きの歩数は最初のアラームの開始から数える。
     * 外歩きの判定がまだなければ（起床の直後）、厳しく見る側に倒す。
     */
    fun strictNow(phase: OutdoorPhase?, now: Instant): Boolean = phase == null || strict(phase.lastWake, now)

    fun windowMin(strict: Boolean): Long = if (strict) STRICT_WINDOW_MIN else WINDOW_MIN
    fun checkMin(strict: Boolean): Long = if (strict) STRICT_CHECK_MIN else CHECK_MIN
    fun confirmMin(strict: Boolean): Long = if (strict) STRICT_CONFIRM_MIN else CONFIRM_MIN

    /** 確認中に歩いたとみなす歩数。厳しい間は20歩。 */
    fun walkSteps(strict: Boolean): Long = if (strict) STRICT_WALK_STEPS else STILL_STEPS

    /** 監視の起点。起床、直近の起床セッションの終わり、顔の検出などの活動のうち、いちばん遅い時刻。 */
    fun origin(since: Instant, lastWake: Instant?, activityAt: Instant? = null): Instant =
        listOfNotNull(since, lastWake, activityAt).max()

    /**
     * 直近 [windowMin] 分の歩数が5歩未満（歩数が読めないときは false）。起点から [windowMin] 分たつまで、
     * 「起きてる」の応答から10分は判定しない（厳しい間は応答では止めないので、応答の猶予も見ない）。
     */
    fun quiet(origin: Instant, now: Instant, windowMin: Long, steps: Long?, awakeUntil: Instant?, strict: Boolean = false): Boolean {
        if (steps == null) return false
        if (now < origin.plus(Duration.ofMinutes(windowMin))) return false
        if (!strict && awakeUntil != null && now < awakeUntil) return false
        return steps < STILL_STEPS
    }

    /** 静止（第1段階の優しい確認を始める）：動いていない。厳しい間は画面が点いていても始める。 */
    fun still(
        origin: Instant, now: Instant, windowMin: Long, steps: Long?, interactive: Boolean, awakeUntil: Instant?,
        strict: Boolean = false
    ): Boolean = (strict || !interactive) && quiet(origin, now, windowMin, steps, awakeUntil, strict)

    /** 布団でスマホ：動いていないが画面は点いている。音は鳴らさず、朝のTODOをもう一度出すだけ。厳しい間は静止として扱う。 */
    fun phoneInBed(
        origin: Instant, now: Instant, windowMin: Long, steps: Long?, interactive: Boolean, awakeUntil: Instant?,
        strict: Boolean = false
    ): Boolean = !strict && interactive && quiet(origin, now, windowMin, steps, awakeUntil)

    /** 第2段階で二度寝と確定するか。確認が保留中で、正午前、歩数が増えていない（厳しい間は画面が点いていても）。歩数が読めなければ増加なし扱い。 */
    fun confirmSleep(
        pending: Boolean, now: Instant, noon: Instant, interactive: Boolean, stepsSinceConfirm: Long?, strict: Boolean = false
    ): Boolean = pending && now < noon && (strict || !interactive) && (stepsSinceConfirm ?: 0L) < walkSteps(strict)

    /** 画面オンやロック解除・「起きてる」で確認を解くか。厳しい間は解かない（歩くかコードを読むまで）。 */
    fun answerDismisses(strict: Boolean): Boolean = !strict
}

/** 音量を [from] から [to] まで [durationMs] かけて直線で上げる。 */
internal fun fadeVolume(elapsedMs: Long, durationMs: Long, from: Float, to: Float): Float {
    if (durationMs <= 0 || elapsedMs >= durationMs) return to
    if (elapsedMs <= 0) return from
    return from + (to - from) * (elapsedMs.toFloat() / durationMs)
}

/** 直近 [recent] を避けて [count] 個から選ぶ。避けると残らないときは直近のうち最も古いものから選び直す。 */
internal fun pickAvoiding(count: Int, recent: List<Int>, random: java.util.Random = java.util.Random()): Int {
    var avoid = recent.takeLast(3).toSet()
    if (count - avoid.size < 1) avoid = recent.takeLast(count - 1).toSet()
    val options = (0 until count).filter { it !in avoid }
    return options[random.nextInt(options.size)]
}
