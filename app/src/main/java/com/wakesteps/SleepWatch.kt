package com.wakesteps

import java.time.Duration
import java.time.Instant

/**
 * 二度寝の監視。起きている間は何もせず、画面が消えたまま歩数が止まったときだけ2段階で確認する。
 * 判断は端末に依存しない関数にしてあり、単体テストできる。
 */
internal object SleepWatch {
    const val CHECK_MIN = 5L
    const val STILL_STEPS = 5L
    const val COOLDOWN_MIN = 10L
    const val CONFIRM_MIN = 3L

    /** 監視の起点。起床（外歩きの開始）か、直近の起床セッションが終わった時刻の遅いほう。 */
    fun origin(since: Instant, lastWake: Instant?): Instant =
        if (lastWake != null && lastWake > since) lastWake else since

    /**
     * 直近 [windowMin] 分の歩数が5歩未満（歩数が読めないときは false）。起点から [windowMin] 分たつまで、
     * 「起きてる」の応答から10分は判定しない。
     */
    fun quiet(origin: Instant, now: Instant, windowMin: Long, steps: Long?, awakeUntil: Instant?): Boolean {
        if (steps == null) return false
        if (now < origin.plus(Duration.ofMinutes(windowMin))) return false
        if (awakeUntil != null && now < awakeUntil) return false
        return steps < STILL_STEPS
    }

    /** 静止（第1段階の優しい確認を始める）：動いておらず、画面も消えている。 */
    fun still(origin: Instant, now: Instant, windowMin: Long, steps: Long?, interactive: Boolean, awakeUntil: Instant?): Boolean =
        !interactive && quiet(origin, now, windowMin, steps, awakeUntil)

    /** 布団でスマホ：動いていないが画面は点いている。音は鳴らさず、朝のTODOをもう一度出すだけ。 */
    fun phoneInBed(origin: Instant, now: Instant, windowMin: Long, steps: Long?, interactive: Boolean, awakeUntil: Instant?): Boolean =
        interactive && quiet(origin, now, windowMin, steps, awakeUntil)

    /** 第2段階で二度寝と確定するか。確認が保留中で、正午前、画面が消えたまま、確認開始以降の歩数が増えていない。歩数が読めなければ増加なし扱い。 */
    fun confirmSleep(pending: Boolean, now: Instant, noon: Instant, interactive: Boolean, stepsSinceConfirm: Long?): Boolean =
        pending && now < noon && !interactive && (stepsSinceConfirm ?: 0L) < STILL_STEPS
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
