package com.wakesteps

import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/** 朝の手順の5ステップ。順番どおりに並べる。玄関のコードを読むと起床が済み、アラームが終わる。 */
enum class MorningStep { CURTAIN, FACE, CLOTHES, ENTRANCE, OUTSIDE }

/**
 * 支度で動いている間は鳴らさないための判断。歩数は鳴らすのを待つためだけに使い、アラームを終わらせる条件にはしない。
 * 20歩・1分前は設計上の判断。
 */
internal object Pace {
    const val STEPS = 20L
    /** また鳴る何秒前に知らせるか。 */
    const val WARN_SEC = 60L
    /** 支度の時間（分）。鳴り始めからこの間だけ、20歩で静かになる。過ぎたら、続けて歩くかコードを読むまで鳴らす。 */
    const val PREP_MIN = 30L

    /** 支度の時間を過ぎたか。振っても歩数は増えるので、いつまでも読まない人は布団にいるとみなす。 */
    fun overdue(startedAt: Long, now: Long): Boolean = now - startedAt >= PREP_MIN * 60_000L

    /**
     * 支度の時間を過ぎたあと、続けて歩いたので静かにするか。[walkedUntil] は3分以上続けて歩いた区間の終わり、
     * [activeAt] は前の活動。前の活動より新しく、そこから再通知間隔 [interval] 分がまだ過ぎていないときだけ。
     */
    fun walkQuiets(walkedUntil: Long?, activeAt: Long, now: Long, interval: Int): Boolean =
        walkedUntil != null && walkedUntil > activeAt && now - walkedUntil < interval * 60_000L

    /** [base] は数え始めの累計、[active] は活動とみなすか。 */
    data class Count(val base: Long, val active: Boolean)

    /** 端末の起動からの累計 [total] が、前の活動（なければ鳴り始め）から20歩以上増えていれば活動とみなす。再起動で累計が戻ったら数え直す。 */
    fun count(base: Long?, total: Long): Count = when {
        base == null || total < base -> Count(total, false)
        total - base >= STEPS -> Count(total, true)
        else -> Count(base, false)
    }

    /** 次に鳴るときの音量の段階。活動のあとは1回目に戻し、反応がないままなら上げる。 */
    fun nextLevel(level: Int, active: Boolean): Int = if (active) 1 else level + 1
}

/** 朝の手順と、その表示・見守りの判断（端末に依存しない部分）。 */
internal object MorningRoutine {
    /** チェックの進捗は日付ごと。保存された日付が今日でなければ空に戻す。 */
    fun load(storedDate: LocalDate?, stored: Set<MorningStep>, today: LocalDate): Set<MorningStep> =
        if (storedDate == today) stored else emptySet()

    /** 次の手順。玄関のコードを読んだあとは、残りの手順を求めず「外へ」。それまでは最初の未達。 */
    fun next(done: Set<MorningStep>): MorningStep? =
        if (MorningStep.ENTRANCE in done) MorningStep.OUTSIDE.takeIf { it !in done }
        else MorningStep.entries.firstOrNull { it !in done }

    /** 玄関は、起床が済んだかどうかで決まる。 */
    fun withEntrance(checked: Set<MorningStep>, woke: Boolean): Set<MorningStep> =
        if (woke) checked + MorningStep.ENTRANCE else checked - MorningStep.ENTRANCE

    fun encode(done: Set<MorningStep>): String = done.joinToString(",") { it.name }

    fun decode(text: String?): Set<MorningStep> =
        text.orEmpty().split(",").mapNotNull { name -> MorningStep.entries.firstOrNull { it.name == name } }.toSet()

    /**
     * 朝のTODO画面を自動で出すか。支度中か、外歩きの判定中だけ。次のときは出さない：
     * アラーム鳴動中、通話中、すでにこの画面オン中に出した、閉じて10分（優しい確認が保留中なら例外）、
     * 玄関のコードを読んだあと（優しい確認が保留中か、[phoneInBed] なら例外）、直近3分ずっと歩いている。
     */
    fun shouldShow(
        active: Boolean, ringing: Boolean, inCall: Boolean, shownThisScreenOn: Boolean,
        dismissedAt: Instant?, now: Instant, gentlePending: Boolean, entranceDone: Boolean, walking: Boolean,
        phoneInBed: Boolean = false
    ): Boolean {
        if (!active || ringing || inCall || shownThisScreenOn || walking) return false
        if (entranceDone && !gentlePending && !phoneInBed) return false
        if (!gentlePending && dismissedAt != null && now < dismissedAt.plus(Duration.ofMinutes(DISMISS_MIN))) return false
        return true
    }

    const val DISMISS_MIN = 10L
}

/**
 * 明るさの判定。[LUX] 以上が [HOLD_MS] 続いたらカーテンが開いたと見なす。途中で下回ればやり直す。
 * 光センサーは値が変わらないとイベントが来ないので、経過は [passed] を呼ぶタイマーで判定する。
 */
internal class LightGate(private val lux: Float = LUX, private val holdMs: Long = HOLD_MS) {
    private var brightSince: Long? = null

    fun onLux(value: Float, nowMs: Long) {
        if (value >= lux) { if (brightSince == null) brightSince = nowMs } else brightSince = null
    }

    fun passed(nowMs: Long): Boolean = brightSince?.let { nowMs - it >= holdMs } == true

    companion object {
        const val LUX = 80f
        const val HOLD_MS = 2_500L
    }
}

/** 顔を洗う判定。顔が見えて平均輝度が一定以上のフレームが続いたらクリア。 */
internal class FaceGate(private val needed: Int = FRAMES) {
    private var streak = 0

    fun onFrame(faceFound: Boolean, meanLuma: Float): Boolean {
        streak = if (faceFound && meanLuma >= MIN_LUMA) streak + 1 else 0
        return streak >= needed
    }

    companion object {
        const val FRAMES = 3
        const val MIN_LUMA = 70f

        /** 向きを直した画像（幅 [uw]・高さ [uh]）の座標を、センサーのままの画像（[rotation] 度回して見せている）の座標に直す。 */
        fun toSensor(x: Int, y: Int, uw: Int, uh: Int, rotation: Int): Pair<Int, Int> = when (rotation) {
            90 -> y to (uw - 1 - x)
            180 -> (uw - 1 - x) to (uh - 1 - y)
            270 -> (uh - 1 - y) to x
            else -> x to y
        }
    }
}
